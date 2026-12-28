package com.webcast.app.tv

import android.content.Context
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import com.webcast.app.R
import com.webcast.app.core.AppMessage
import java.io.File
import java.io.IOException
import java.io.InputStream

/** An expected failure that is explained on the phone. */
class UserError(
    val reason: AppMessage,
    val argument: String = "",
    val missingBytes: Long = 0L
) : Exception(reason.code)

/** Files that phones sent to this TV. Safe to use from several HTTP threads. */
class FileStore(private val context: Context) {

    companion object {
        private const val PART_SUFFIX = ".part"
        private const val MAX_NAME_LENGTH = 120
        /** Kept free so that the TV itself stays responsive. */
        private const val RESERVED_BYTES = 500L * 1000 * 1000
    }

    private val dir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "shared").apply { mkdirs() }
    private var incomingBytes = 0L

    val freeBytes: Long get() = (dir.usableSpace - RESERVED_BYTES).coerceAtLeast(0L)
    val totalBytes: Long get() = dir.totalSpace

    init {
        dir.listFiles { file -> file.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
    }

    fun list(): List<File> =
        dir.listFiles { file -> file.isFile && !file.name.endsWith(PART_SUFFIX) }
            .orEmpty()
            .sortedByDescending { it.lastModified() }

    /** Only returns files that are in the list, so a name can never point outside the folder. */
    fun find(name: String): File? = list().firstOrNull { it.name == name }

    fun delete(name: String): Boolean = find(name)?.delete() == true

    fun checkSpace(name: String, size: Long) = checkBytes(requiredBytes(name, size))

    @Synchronized
    fun checkBytes(bytes: Long) {
        val missing = bytes + incomingBytes - freeBytes
        if (missing > 0) {
            throw UserError(AppMessage.NO_SPACE, Formatter.formatShortFileSize(context, missing), missing)
        }
    }

    /** With [replace], a file of the same name is overwritten instead of kept next to the new one. */
    fun receive(name: String, size: Long, input: InputStream, replace: Boolean): File {
        if (size <= 0) throw UserError(AppMessage.FILE_EMPTY)
        val safeName = sanitize(name)
        val part = reserve(safeName, size)
        try {
            part.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var remaining = size
                while (remaining > 0) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count < 0) throw UserError(AppMessage.INTERRUPTED)
                    out.write(buffer, 0, count)
                    remaining -= count
                }
            }
            return publish(part, safeName, replace)
        } catch (e: IOException) {
            throw UserError(AppMessage.INTERRUPTED)
        } finally {
            part.delete()
            synchronized(this) { incomingBytes -= requiredBytes(safeName, size) }
        }
    }

    @Synchronized
    private fun reserve(name: String, size: Long): File {
        checkSpace(name, size)
        val part = File.createTempFile("upload", PART_SUFFIX, dir)
        incomingBytes += requiredBytes(name, size)
        return part
    }

    @Synchronized
    private fun publish(part: File, name: String, replace: Boolean): File {
        val stem = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var target = File(dir, name)
        var number = 1
        while (!replace && target.exists()) target = File(dir, "$stem (${number++})$extension")
        if (!part.renameTo(target)) throw UserError(AppMessage.SAVE_FAILED)
        target.setLastModified(System.currentTimeMillis())
        return target
    }

    /** Installing needs a second temporary copy of an APK. */
    private fun requiredBytes(name: String, size: Long) = if (kindOf(name) == Kind.APK) size * 2 else size

    private fun sanitize(name: String): String {
        val clean = name.substringAfterLast('/').substringAfterLast('\\')
            .filter { !it.isISOControl() && it !in ":*?\"<>|" }
            .trim().trimStart('.')
        val extension = clean.substringAfterLast('.', "").take(16)
        val short = if (clean.length <= MAX_NAME_LENGTH) clean else {
            clean.take(MAX_NAME_LENGTH - extension.length - 1).trimEnd('.') + ".$extension"
        }
        val safe = if (short.endsWith(PART_SUFFIX)) short + "_" else short
        return safe.ifEmpty { context.getString(R.string.default_file_name) }
    }
}

enum class Kind { APK, WEB, IMAGE, VIDEO, OTHER }

fun mimeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"

fun kindOf(name: String): Kind {
    val mime = mimeOf(name)
    return when {
        name.endsWith(".apk", ignoreCase = true) -> Kind.APK
        mime == "text/html" || mime == "application/xhtml+xml" -> Kind.WEB
        mime.startsWith("image/") -> Kind.IMAGE
        mime.startsWith("video/") -> Kind.VIDEO
        else -> Kind.OTHER
    }
}
