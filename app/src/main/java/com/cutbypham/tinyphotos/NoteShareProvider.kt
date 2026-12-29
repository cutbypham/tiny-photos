package com.cutbypham.tinyphotos

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Tiny zero-dependency read-only ContentProvider for sharing temporary annotated notes from cache. */
class NoteShareProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun resolveNoteFile(uri: Uri): File? {
        val ctx = context ?: return null
        val name = uri.lastPathSegment ?: return null
        if (name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\")) {
            return null
        }
        return try {
            val notesDir = File(ctx.cacheDir, "notes")
            val dirCanonical = notesDir.canonicalPath
            val file = File(notesDir, name)
            val fileCanonical = file.canonicalPath
            if (!fileCanonical.startsWith(dirCanonical + File.separator)) return null
            if (!file.exists() || !file.isFile) return null
            file
        } catch (_: Throwable) {
            null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val file = resolveNoteFile(uri) ?: return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolveNoteFile(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        val row = cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        c.addRow(row)
        return c
    }

    override fun getType(uri: Uri): String = "image/jpeg"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "com.cutbypham.tinyphotos.notes"
        fun uriFor(fileName: String): Uri = Uri.parse("content://$AUTHORITY/$fileName")
    }
}
