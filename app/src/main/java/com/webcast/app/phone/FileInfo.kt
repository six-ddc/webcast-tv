package com.webcast.app.phone

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.webcast.app.R

/** Name and size of a file from another app. [size] is -1 if unknown. */
data class FileInfo(val name: String, val size: Long) {

    companion object {
        fun read(context: Context, uri: Uri): FileInfo {
            var name = context.getString(R.string.default_file_name)
            var size = -1L
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameColumn >= 0) cursor.getString(nameColumn)?.let { name = it }
                        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
                    }
                }
                if (size < 0) {
                    size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                }
            } catch (_: Exception) {
                // Whoever uses the file reports that it cannot be read.
            }
            if (!name.contains('.')) {
                // Without an extension the TV could not tell what the file is.
                MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri))
                    ?.let { name = "$name.$it" }
            }
            return FileInfo(name, size)
        }

        fun typeOf(context: Context, uri: Uri, name: String): String {
            val byName = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            return byName ?: context.contentResolver.getType(uri) ?: "application/octet-stream"
        }
    }
}
