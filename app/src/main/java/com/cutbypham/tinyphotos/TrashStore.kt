package com.cutbypham.tinyphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.File

data class TrashedItem(
    val file: File,
    val originalPath: String,
    val isVideo: Boolean,
    val trashedAtMs: Long
)

object TrashStore {
    private const val PREFS = "tiny_trash_map"
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L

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

    fun listTrashed(context: Context): List<TrashedItem> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dir = trashDir()
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name != ".nomedia" }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        return files.map { f ->
            val orig = prefs.getString(f.name, "") ?: ""
            TrashedItem(
                file = f,
                originalPath = orig,
                isVideo = isVideoName(f.name),
                trashedAtMs = f.lastModified()
            )
        }
    }

    fun moveToTrash(context: Context, item: MediaItem): Boolean {
        return try {
            val src = if (item.filePath.isNotEmpty()) File(item.filePath) else return false
            if (!src.exists()) return false
            val dir = trashDir()
            val destName = "${System.currentTimeMillis()}_${src.name}"
            val dest = File(dir, destName)
            val moved = src.renameTo(dest)
            if (moved) {
                dest.setLastModified(System.currentTimeMillis())
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(destName, src.absolutePath)
                    .apply()
            } else {
                src.delete()
            }
            try {
                context.contentResolver.delete(item.uri, null, null)
            } catch (_: Throwable) {}
            true
        } catch (_: Throwable) {
            false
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
                val origName = src.name.substringAfter('_', src.name)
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
            val ok = src.renameTo(finalDest)
            if (ok) {
                prefs.edit().remove(src.name).apply()
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(finalDest.absolutePath),
                    null,
                    null
                )
            }
            ok
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteForever(context: Context, trashed: TrashedItem): Boolean {
        val ok = try { trashed.file.delete() } catch (_: Throwable) { false }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(trashed.file.name)
            .apply()
        return ok
    }

    fun emptyAll(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        trashDir().listFiles()?.forEach { f ->
            if (f.isFile && f.name != ".nomedia") {
                try { f.delete() } catch (_: Throwable) {}
                prefs.remove(f.name)
            }
        }
        prefs.apply()
    }

    fun cleanupOld(context: Context) {
        val dir = trashDir()
        val cutoff = System.currentTimeMillis() - SEVEN_DAYS_MS
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        var changed = false
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != ".nomedia" && f.lastModified() < cutoff) {
                try { f.delete() } catch (_: Throwable) {}
                prefs.remove(f.name)
                changed = true
            }
        }
        if (changed) prefs.apply()
    }

    fun decodeThumb(item: TrashedItem, maxPx: Int): Bitmap? {
        return try {
            if (item.isVideo) {
                ThumbnailUtils.createVideoThumbnail(item.file, Size(maxPx, maxPx), null)
            } else {
                val src = ImageDecoder.createSource(item.file)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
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
