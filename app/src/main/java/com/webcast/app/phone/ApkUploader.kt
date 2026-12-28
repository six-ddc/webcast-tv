package com.webcast.app.phone

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Sends one APK at a time to the TV. Lives outside the activity so rotation does not stop it. */
object ApkUploader {

    interface Listener {
        /** [percent] is null when nothing is being sent. */
        fun onUploadProgress(percent: Int?)
        fun onUploadMessage(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var percent: Int? = null
    @Volatile
    private var call: Call? = null
    @Volatile
    private var cancelled = false

    val isUploading get() = percent != null

    var listener: Listener? = null
        set(value) {
            field = value
            value?.onUploadProgress(percent)
        }

    fun start(context: Context, uri: Uri, host: String, port: Int) {
        if (isUploading) return
        cancelled = false
        setProgress(0)
        val appContext = context.applicationContext
        thread(name = "ApkUploader") {
            val message = try {
                upload(appContext, uri, host, port)
            } catch (e: Exception) {
                if (cancelled) "已取消传输" else "传输失败，请检查电视连接后重试"
            }
            mainHandler.post {
                call = null
                setProgress(null)
                listener?.onUploadMessage(message)
            }
        }
    }

    fun cancel() {
        cancelled = true
        call?.cancel()
    }

    private fun upload(context: Context, uri: Uri, host: String, port: Int): String {
        val (name, size) = describe(context, uri)
        if (size <= 0) return "无法读取文件大小，请把安装包保存到手机后再选"

        val base = HttpUrl.Builder().scheme("http").host(host).port(port).addPathSegment("apk")
        val prepareUrl = base.build().newBuilder().addPathSegment("prepare").build()
        post(prepareUrl, ByteArray(0).toRequestBody())?.let { return it }

        val uploadUrl = base.addQueryParameter("name", name).build()
        return post(uploadUrl, ApkBody(context, uri, size)) ?: "$name 已传到电视，请在电视上确认安装"
    }

    /** Returns the TV's error message, or null on success. */
    private fun post(url: HttpUrl, body: RequestBody): String? {
        val request = Request.Builder().url(url).header("X-WebCast", "1").post(body).build()
        val current = client.newCall(request)
        call = current
        if (cancelled) throw IOException("Cancelled")
        current.execute().use { response ->
            if (response.code == 404) return "电视端版本过旧，请先更新电视端"
            val json = JSONObject(response.body?.string().orEmpty())
            return json.optString("error").ifEmpty { null }
        }
    }

    private fun describe(context: Context, uri: Uri): Pair<String, Long> {
        var name = "安装包"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameColumn >= 0) cursor.getString(nameColumn)?.let { name = it }
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
            }
        }
        if (size <= 0) {
            size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }
        return name to size
    }

    private fun setProgress(value: Int?) {
        if (percent == value) return
        percent = value
        listener?.onUploadProgress(value)
    }

    private class ApkBody(
        private val context: Context,
        private val uri: Uri,
        private val size: Long
    ) : RequestBody() {
        override fun contentType(): MediaType = "application/vnd.android.package-archive".toMediaType()

        override fun contentLength(): Long = size

        override fun isOneShot(): Boolean = true

        override fun writeTo(sink: BufferedSink) {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open file")
            input.use {
                val buffer = ByteArray(64 * 1024)
                var sent = 0L
                var lastPercent = 0
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    sent += count
                    val current = (sent * 100 / size).toInt().coerceAtMost(100)
                    if (current != lastPercent) {
                        lastPercent = current
                        mainHandler.post { if (isUploading) setProgress(current) }
                    }
                }
            }
        }
    }
}
