package com.cutbypham.tinyphotos

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import java.util.Locale

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val mimeType: String,
    val isVideo: Boolean,
    val dateTakenMs: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val folderPath: String,
    val filePath: String
) {
    /** Height / Width ratio clamped so extreme panoramas/screenshots keep the river flowing smoothly. */
    val heightRatio: Float
        get() {
            if (width <= 0 || height <= 0) return 1.0f
            return (height.toFloat() / width.toFloat()).coerceIn(0.58f, 1.80f)
        }

    fun formattedDuration(): String {
        val totalSec = durationMs / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }
}

object MediaStoreRepo {
    @Volatile
    var items: List<MediaItem> = emptyList()

    fun queryAll(resolver: ContentResolver): List<MediaItem> {
        val list = ArrayList<MediaItem>(256)
        queryTable(
            resolver = resolver,
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
            out = list
        )
        queryTable(
            resolver = resolver,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
            out = list
        )
        list.sortByDescending { it.dateTakenMs }
        items = list
        return list
    }

    private fun queryTable(
        resolver: ContentResolver,
        collection: Uri,
        isVideo: Boolean,
        out: MutableList<MediaItem>
    ) {
        val projection = if (isVideo) {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.ORIENTATION,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATA,
                MediaStore.Video.VideoColumns.DURATION
            )
        } else {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.ORIENTATION,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATA
            )
        }

        resolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.MediaColumns.DATE_TAKEN} DESC, ${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val mimeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val takenIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
            val addedIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val modIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val wIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val hIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val oIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.ORIENTATION)
            val relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            val durIdx = if (isVideo) c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION) else -1

            while (c.moveToNext()) {
                val id = c.getLong(idIdx)
                val mime = c.getString(mimeIdx) ?: if (isVideo) "video/*" else "image/*"
                val takenMs = if (takenIdx >= 0 && !c.isNull(takenIdx)) c.getLong(takenIdx) else 0L
                val dateAddedSec = c.getLong(addedIdx)
                val dateModSec = c.getLong(modIdx)
                val relPath = if (relIdx >= 0 && !c.isNull(relIdx)) {
                    c.getString(relIdx).trimEnd('/')
                } else ""
                val filePath = if (dataIdx >= 0 && !c.isNull(dataIdx)) c.getString(dataIdx) else ""
                val fileModMs = if (filePath.isNotEmpty()) {
                    try { java.io.File(filePath).lastModified() } catch (_: Throwable) { 0L }
                } else 0L
                val rawDateMs = when {
                    takenMs > 0L -> takenMs
                    fileModMs > 0L -> fileModMs
                    dateModSec > 0L -> dateModSec * 1000L
                    else -> dateAddedSec * 1000L
                }
                val rawW = c.getInt(wIdx)
                val rawH = c.getInt(hIdx)
                val orientation = c.getInt(oIdx)
                val rotated = orientation == 90 || orientation == 270
                val w = if (rotated) rawH else rawW
                val h = if (rotated) rawW else rawH
                val duration = if (durIdx >= 0) c.getLong(durIdx) else 0L
                val uri = ContentUris.withAppendedId(collection, id)
                out.add(MediaItem(id, uri, mime, isVideo, rawDateMs, w, h, duration, relPath, filePath))
            }
        }
    }
}
