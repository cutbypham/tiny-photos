package com.cutbypham.tinyphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.util.Size
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

data class TrashedItem(
    val file: File,
    val originalPath: String,
    val isVideo: Boolean,
    val trashedAtMs: Long
)

object TrashStore {
    private const val PREFS = "tiny_trash_map"
    private const val TS_PREFIX = "ts:"
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val SEVEN_DAYS_MS = 7L * DAY_MS
    private val seq = AtomicInteger(0)
    private val trashPrefixRegex = Regex("^\\d+_(\\d+_)?")

    fun canDirectTrash(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    fun trashDir(): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            ".tiny_trash"
        )
        if (!dir.exists()) dir.mkdirs()
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) try { nomedia.createNewFile() } catch (_: Throwable) {}
        return dir
    }

    fun count(): Int {
        val dir = trashDir()
        return dir.listFiles()?.count { it.isFile && it.name != ".nomedia" } ?: 0
    }

    fun originalFileName(trashed: TrashedItem): String {
        if (trashed.originalPath.isNotEmpty()) {
            return trashed.originalPath.substringAfterLast('/')
        }
        return trashed.file.name.replaceFirst(trashPrefixRegex, "")
    }

    fun daysLeft(trashed: TrashedItem): Int {
        val remainingMs = (trashed.trashedAtMs + SEVEN_DAYS_MS) - System.currentTimeMillis()
        return ((remainingMs + DAY_MS - 1L) / DAY_MS).toInt().coerceIn(0, 7)
    }

    fun listTrashed(context: Context): List<TrashedItem> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dir = trashDir()
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name != ".nomedia" }
            ?: emptyList()
        return files.map { f ->
            val orig = prefs.getString(f.name, "") ?: ""
            val trashedAt = prefs.getLong("$TS_PREFIX${f.name}", f.lastModified())
            TrashedItem(
                file = f,
                originalPath = orig,
                isVideo = isVideoName(f.name),
                trashedAtMs = trashedAt
            )
        }.sortedByDescending { it.trashedAtMs }
    }

    /** Moves item into .tiny_trash without mutating original mtime. Returns null on failure. */
    fun moveToTrash(context: Context, item: MediaItem): TrashedItem? {
        return try {
            val src = if (item.filePath.isNotEmpty()) File(item.filePath) else return null
            if (!src.exists()) return null
            val dir = trashDir()
            val now = System.currentTimeMillis()
            val destName = "${now}_${seq.incrementAndGet()}_${src.name}"
            val dest = File(dir, destName)
            val moved = safeMove(src, dest)
            if (!moved) return null

            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(destName, src.absolutePath)
                .putLong("$TS_PREFIX$destName", now)
                .apply()

            val deletedRows = try {
                context.contentResolver.delete(item.uri, null, null)
            } catch (_: Throwable) {
                0
            }
            if (deletedRows <= 0) {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(src.absolutePath),
                    null,
                    null
                )
            }
            MediaStoreRepo.dirty = true
            TrashedItem(
                file = dest,
                originalPath = src.absolutePath,
                isVideo = item.isVideo,
                trashedAtMs = now
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun restore(context: Context, trashed: TrashedItem): Boolean {
        return try {
            val src = trashed.file
            if (!src.exists()) return false
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val savedPath = trashed.originalPath
            val dest = if (savedPath.isNotEmpty()) {
                File(savedPath)
            } else {
                val origName = originalFileName(trashed)
                File(
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                        "Restored"
                    ),
                    origName
                )
            }
            dest.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val finalDest = if (dest.exists()) {
                val dot = dest.name.lastIndexOf('.')
                val base = if (dot > 0) dest.name.substring(0, dot) else dest.name
                val ext = if (dot > 0) dest.name.substring(dot) else ""
                File(dest.parentFile, "${base}_${System.currentTimeMillis()}$ext")
            } else {
                dest
            }
            val ok = safeMove(src, finalDest)
            if (ok) {
                prefs.edit()
                    .remove(src.name)
                    .remove("$TS_PREFIX${src.name}")
                    .apply()
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(finalDest.absolutePath),
                    null,
                    null
                )
                MediaStoreRepo.dirty = true
            }
            ok
        } catch (_: Throwable) {
            false
        }
    }

    /** Rename first; if cross-mount fails, copy+verify+preserve mtime before deleting source. */
    private fun safeMove(src: File, dest: File): Boolean {
        if (src.renameTo(dest)) return true
        if (!src.canRead()) return false
        val origMtime = src.lastModified()
        val expectedLen = src.length()
        return try {
            FileInputStream(src).use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (!dest.exists() || dest.length() != expectedLen) {
                try { dest.delete() } catch (_: Throwable) {}
                return false
            }
            if (origMtime > 0L) {
                try { dest.setLastModified(origMtime) } catch (_: Throwable) {}
            }
            if (!src.delete()) {
                try { dest.delete() } catch (_: Throwable) {}
                return false
            }
            true
        } catch (_: Throwable) {
            try { if (dest.exists()) dest.delete() } catch (_: Throwable) {}
            false
        }
    }

    fun deleteForever(context: Context, trashed: TrashedItem): Boolean {
        val ok = try { trashed.file.delete() } catch (_: Throwable) { false }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(trashed.file.name)
            .remove("$TS_PREFIX${trashed.file.name}")
            .apply()
        return ok
    }

    fun emptyAll(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        trashDir().listFiles()?.forEach { f ->
            if (f.isFile && f.name != ".nomedia") {
                try { f.delete() } catch (_: Throwable) {}
                prefs.remove(f.name)
                prefs.remove("$TS_PREFIX${f.name}")
            }
        }
        prefs.apply()
    }

    fun cleanupOld(context: Context) {
        val dir = trashDir()
        val cutoff = System.currentTimeMillis() - SEVEN_DAYS_MS
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefs = sp.edit()
        var changed = false
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != ".nomedia") {
                val trashedAt = sp.getLong("$TS_PREFIX${f.name}", f.lastModified())
                if (trashedAt < cutoff) {
                    try { f.delete() } catch (_: Throwable) {}
                    prefs.remove(f.name)
                    prefs.remove("$TS_PREFIX${f.name}")
                    changed = true
                }
            }
        }
        if (changed) prefs.apply()
    }

    fun decodeThumb(item: TrashedItem, maxPx: Int, signal: CancellationSignal? = null): Bitmap? {
        return decodeFileThumb(item.file, item.isVideo, maxPx, signal)
    }

    fun decodeFileThumb(
        file: File,
        isVideo: Boolean,
        maxPx: Int,
        signal: CancellationSignal? = null
    ): Bitmap? {
        if (signal?.isCanceled == true) return null
        return try {
            if (isVideo) {
                ThumbnailUtils.createVideoThumbnail(file, Size(maxPx, maxPx), signal)
            } else {
                val src = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    if (signal?.isCanceled == true) return@decodeBitmap
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > maxPx) {
                        val s = maxPx.toFloat() / longest.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * s).toInt().coerceAtLeast(1),
                            (info.size.height * s).toInt().coerceAtLeast(1)
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun isVideoName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".mp4") || lower.endsWith(".mov") ||
            lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".3gp")
    }
}
