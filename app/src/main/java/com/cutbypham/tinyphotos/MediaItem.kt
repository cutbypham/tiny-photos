package com.cutbypham.tinyphotos

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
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
    val filePath: String,
    val fileNameLower: String = filePath.substringAfterLast('/', "").lowercase(Locale.ROOT),
    val folderLower: String = folderPath.lowercase(Locale.ROOT),
    val mimeLower: String = mimeType.lowercase(Locale.ROOT),
    val monthLabelLower: String = ""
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

    @Volatile
    var dirty: Boolean = true

    fun queryAll(resolver: ContentResolver): List<MediaItem> {
        val list = ArrayList<MediaItem>(256)
        val cal = Calendar.getInstance()
        val monthFmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
        val monthCache = HashMap<Int, String>(24)
        queryTable(
            resolver = resolver,
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
            cal = cal,
            monthFmt = monthFmt,
            monthCache = monthCache,
            out = list
        )
        queryTable(
            resolver = resolver,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
            cal = cal,
            monthFmt = monthFmt,
            monthCache = monthCache,
            out = list
        )
        list.sortByDescending { it.dateTakenMs }
        items = list
        dirty = false
        return list
    }

    fun querySingle(resolver: ContentResolver, uri: Uri): MediaItem? {
        return try {
            val mimeGuess = resolver.getType(uri) ?: "image/*"
            val isVideo = mimeGuess.startsWith("video/")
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
            resolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return null
                val idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID)
                val mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val takenIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val addedIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val wIdx = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                val hIdx = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                val oIdx = c.getColumnIndex(MediaStore.MediaColumns.ORIENTATION)
                val relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val durIdx = if (isVideo) c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION) else -1

                val id = if (idIdx >= 0 && !c.isNull(idIdx)) c.getLong(idIdx) else System.currentTimeMillis()
                val mime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else mimeGuess
                val takenMs = if (takenIdx >= 0 && !c.isNull(takenIdx)) c.getLong(takenIdx) else 0L
                val dateAddedSec = if (addedIdx >= 0 && !c.isNull(addedIdx)) c.getLong(addedIdx) else 0L
                val dateModSec = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                val relPath = if (relIdx >= 0 && !c.isNull(relIdx)) c.getString(relIdx).trimEnd('/') else ""
                val filePath = if (dataIdx >= 0 && !c.isNull(dataIdx)) c.getString(dataIdx) else ""
                val rawDateMs = when {
                    takenMs > 0L -> takenMs
                    else -> {
                        val fileModMs = if (filePath.isNotEmpty()) {
                            try { File(filePath).lastModified() } catch (_: Throwable) { 0L }
                        } else 0L
                        when {
                            fileModMs > 0L -> fileModMs
                            dateModSec > 0L -> dateModSec * 1000L
                            dateAddedSec > 0L -> dateAddedSec * 1000L
                            else -> System.currentTimeMillis()
                        }
                    }
                }
                val rawW = if (wIdx >= 0 && !c.isNull(wIdx)) c.getInt(wIdx) else 0
                val rawH = if (hIdx >= 0 && !c.isNull(hIdx)) c.getInt(hIdx) else 0
                val orientation = if (oIdx >= 0 && !c.isNull(oIdx)) c.getInt(oIdx) else 0
                val rotated = orientation == 90 || orientation == 270
                val w = if (rotated) rawH else rawW
                val h = if (rotated) rawW else rawH
                val duration = if (durIdx >= 0 && !c.isNull(durIdx)) c.getLong(durIdx) else 0L
                val monthFmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
                val monthLabelLower = monthFmt.format(Date(rawDateMs)).lowercase(Locale.ROOT)
                MediaItem(
                    id = id,
                    uri = uri,
                    mimeType = mime,
                    isVideo = isVideo,
                    dateTakenMs = rawDateMs,
                    width = w,
                    height = h,
                    durationMs = duration,
                    folderPath = relPath,
                    filePath = filePath,
                    monthLabelLower = monthLabelLower
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun queryTable(
        resolver: ContentResolver,
        collection: Uri,
        isVideo: Boolean,
        cal: Calendar,
        monthFmt: SimpleDateFormat,
        monthCache: HashMap<Int, String>,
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
                val rawDateMs = if (takenMs > 0L) {
                    takenMs
                } else {
                    val fileModMs = if (filePath.isNotEmpty()) {
                        try { File(filePath).lastModified() } catch (_: Throwable) { 0L }
                    } else 0L
                    when {
                        fileModMs > 0L -> fileModMs
                        dateModSec > 0L -> dateModSec * 1000L
                        else -> dateAddedSec * 1000L
                    }
                }
                cal.timeInMillis = rawDateMs
                val monthKey = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
                val monthLabelLower = monthCache.getOrPut(monthKey) {
                    monthFmt.format(Date(rawDateMs)).lowercase(Locale.ROOT)
                }
                val rawW = c.getInt(wIdx)
                val rawH = c.getInt(hIdx)
                val orientation = c.getInt(oIdx)
                val rotated = orientation == 90 || orientation == 270
                val w = if (rotated) rawH else rawW
                val h = if (rotated) rawW else rawH
                val duration = if (durIdx >= 0) c.getLong(durIdx) else 0L
                val uri = ContentUris.withAppendedId(collection, id)
                out.add(
                    MediaItem(
                        id = id,
                        uri = uri,
                        mimeType = mime,
                        isVideo = isVideo,
                        dateTakenMs = rawDateMs,
                        width = w,
                        height = h,
                        durationMs = duration,
                        folderPath = relPath,
                        filePath = filePath,
                        monthLabelLower = monthLabelLower
                    )
                )
            }
        }
    }
}
