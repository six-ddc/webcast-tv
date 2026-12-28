package com.webcast.app.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.webcast.app.core.AppMessage
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import kotlin.concurrent.thread

/** Sends files to the TV one after another. Lives outside the activity, so rotation does not stop it. */
object FileUploader {

    enum class Action {
        /** Keep the file on the TV. */
        SAVE,
        /** Keep it and show it right away. */
        OPEN,
        /** Install an APK without keeping it. */
        INSTALL
    }

    data class Item(val uri: Uri, val name: String, val size: Long, val action: Action)

    data class Progress(val name: String, val percent: Int, val bytesPerSecond: Long, val waiting: Int)

    interface Listener {
        /** [progress] is null when nothing is being sent. */
        fun onUploadProgress(progress: Progress?)
        fun onUploadFailed(item: Item, error: TvError)
        /** The TV opened a file that was sent with [Action.OPEN], or could not open it. */
        fun onSentFileOpened(name: String, error: TvError?)
    }

    private const val UPDATE_INTERVAL_MS = 300L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Item>()
    private var current: Item? = null
    private var progress: Progress? = null
    @Volatile
    private var call: Call? = null
    @Volatile
    private var cancelled = false

    var listener: Listener? = null
        set(value) {
            field = value
            value?.onUploadProgress(progress)
        }

    /** Must be called while the picker's permission is still valid, so the size can be read. */
    fun add(context: Context, uris: List<Uri>, action: Action = Action.SAVE) {
        val appContext = context.applicationContext
        for (uri in uris) {
            try {
                appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some file managers only grant access while the picking screen is open.
            }
            queue.addLast(describe(appContext, uri, action))
        }
        startNext(appContext)
    }

    fun retry(context: Context, item: Item) {
        queue.addFirst(item)
        startNext(context.applicationContext)
    }

    fun cancelCurrent() {
        cancelled = true
        call?.cancel()
    }

    private fun startNext(context: Context) {
        if (current != null) return
        val item = queue.removeFirstOrNull()
        current = item
        if (item == null) {
            publish(null)
            return
        }
        cancelled = false
        publish(Progress(item.name, 0, 0, queue.size))
        thread(name = "FileUploader") {
            val error = try {
                if (item.size < 0) throw TvError(AppMessage.SIZE_UNKNOWN)
                checkReadable(context, item)
                if (item.action == Action.INSTALL) {
                    TvApi.checkInstall(item.size)
                } else {
                    TvApi.checkSpace(item.name, item.size)
                }
                if (cancelled) throw IOException("Cancelled")
                val body = FileBody(context, item)
                if (item.action == Action.INSTALL) {
                    TvApi.installNow(item.name, body) { call = it }
                } else {
                    val sent = TvApi.upload(item.name, body) { call = it }
                    if (item.action == Action.OPEN && sent.canOpen) openSent(context, sent.name)
                }
                null
            } catch (e: Exception) {
                if (cancelled) null else TvApi.readable(e)
            }
            mainHandler.post {
                call = null
                current = null
                if (error != null) {
                    listener?.onUploadFailed(item, error)
                } else {
                    releasePermission(context, item.uri)
                }
                startNext(context)
            }
        }
    }

    private fun openSent(context: Context, name: String) {
        val error = try {
            TvApi.openNow(name)
            null
        } catch (e: Exception) {
            TvApi.readable(e)
        }
        mainHandler.post {
            if (error == null) HistoryStore.get(context).add(HistoryStore.fileUrl(name), name)
            listener?.onSentFileOpened(name, error)
        }
    }

    private fun checkReadable(context: Context, item: Item) {
        try {
            context.contentResolver.openInputStream(item.uri)?.close() ?: throw IOException("No content")
        } catch (_: Exception) {
            throw TvError(AppMessage.FILE_UNREADABLE)
        }
    }

    private fun publish(value: Progress?) {
        progress = value
        listener?.onUploadProgress(value)
    }

    private fun releasePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
    }

    private fun describe(context: Context, uri: Uri, action: Action): Item {
        val info = FileInfo.read(context, uri)
        return Item(uri, info.name, info.size, action)
    }

    private class FileBody(private val context: Context, private val item: Item) : RequestBody() {
        override fun contentType(): MediaType = "application/octet-stream".toMediaType()

        override fun contentLength(): Long = item.size

        override fun isOneShot(): Boolean = true

        override fun writeTo(sink: BufferedSink) {
            val input = context.contentResolver.openInputStream(item.uri) ?: throw IOException("Cannot open the file")
            input.use {
                val buffer = ByteArray(64 * 1024)
                var sent = 0L
                var reportedAt = SystemClock.elapsedRealtime()
                var reportedBytes = 0L
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    sent += count
                    val now = SystemClock.elapsedRealtime()
                    if (now - reportedAt >= UPDATE_INTERVAL_MS) {
                        val speed = (sent - reportedBytes) * 1000 / (now - reportedAt)
                        val percent = (sent * 100 / item.size.coerceAtLeast(1)).toInt().coerceAtMost(100)
                        reportedAt = now
                        reportedBytes = sent
                        mainHandler.post {
                            if (current === item) publish(Progress(item.name, percent, speed, queue.size))
                        }
                    }
                }
            }
        }
    }
}
