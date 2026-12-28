package com.webcast.app.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.DateUtils
import androidx.core.content.ContextCompat
import com.webcast.app.R

data class AlbumItem(
    val uri: Uri,
    val name: String,
    val type: String,
    val size: Long,
    val durationMs: Long,
    val folder: String
) {
    val isVideo: Boolean get() = type.startsWith("video/")
    val duration: String get() = DateUtils.formatElapsedTime(durationMs / 1000).removePrefix("0").ifEmpty { "0:00" }
}

data class AlbumFolder(val name: String, val items: List<AlbumItem>)

/** Reads the photos and videos on this phone. */
object MediaLibrary {

    enum class Access { NONE, PARTIAL, FULL }

    private const val COLUMN_FOLDER = "bucket_display_name"
    private const val COLUMN_DURATION = "duration"

    val permissions: Array<String>
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun access(context: Context): Access {
        fun granted(name: String) =
            ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) Access.FULL else Access.NONE
        }
        val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
        val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
        val selected = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        return when {
            images && videos -> Access.FULL
            images || videos || selected -> Access.PARTIAL
            else -> Access.NONE
        }
    }

    /** Blocking. Newest first. */
    fun load(context: Context): List<AlbumItem> {
        val items = mutableListOf<AlbumItem>()
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            COLUMN_DURATION,
            COLUMN_FOLDER
        )
        val image = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        val video = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            columns,
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN ($image, $video)",
            null,
            "${MediaStore.Files.FileColumns.DATE_ADDED} DESC, ${MediaStore.Files.FileColumns._ID} DESC"
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val isVideo = cursor.getInt(1) == video
                val base = if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
                items += AlbumItem(
                    uri = ContentUris.withAppendedId(base, cursor.getLong(0)),
                    name = cursor.getString(2) ?: "",
                    type = cursor.getString(3) ?: if (isVideo) "video/mp4" else "image/jpeg",
                    size = cursor.getLong(4),
                    durationMs = cursor.getLong(5),
                    folder = cursor.getString(6) ?: context.getString(R.string.folder_other)
                )
            }
        }
        return items
    }

    fun folders(context: Context, items: List<AlbumItem>): List<AlbumFolder> {
        val result = mutableListOf(AlbumFolder(context.getString(R.string.folder_all), items))
        val videos = items.filter { it.isVideo }
        if (videos.isNotEmpty()) result += AlbumFolder(context.getString(R.string.folder_videos), videos)
        items.groupBy { it.folder }
            .map { (name, list) -> AlbumFolder(localName(context, name), list) }
            .sortedByDescending { it.items.size }
            .let { result += it }
        return result
    }

    /** Describes a file shared from another app. */
    fun describe(context: Context, uri: Uri): AlbumItem {
        val info = FileInfo.read(context, uri)
        return AlbumItem(uri, info.name, FileInfo.typeOf(context, uri, info.name), info.size, 0L, "")
    }

    private fun localName(context: Context, folder: String) = when (folder.lowercase()) {
        "camera" -> context.getString(R.string.folder_camera)
        "screenshots", "screenshot" -> context.getString(R.string.folder_screenshots)
        "weixin", "wechat" -> context.getString(R.string.folder_wechat)
        "download", "downloads" -> context.getString(R.string.folder_downloads)
        "pictures" -> context.getString(R.string.folder_pictures)
        "movies" -> context.getString(R.string.folder_movies)
        "screenrecorder", "screen recordings", "screenrecordings" -> context.getString(R.string.folder_recordings)
        else -> folder
    }
}
