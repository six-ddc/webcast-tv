package com.webcast.app.tv

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.webcast.app.core.AppConfig
import org.json.JSONObject
import org.json.JSONTokener

/** Shows photos and videos that stay on the phone, and reports progress. Use on the main thread. */
class AlbumPlayer(
    private val webView: WebView,
    private val openPage: (url: String) -> Unit,
    private val sendStatus: (JSONObject) -> Unit
) {
    companion object {
        const val PATH = "/album"
        private const val POLL_MS = 500L
    }

    private val pageUrl = "http://127.0.0.1:${AppConfig.HTTP_PORT}$PATH"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val poll = Runnable { readStatus() }
    var isActive = false
        private set
    private var loaded = false
    private var pending: JSONObject? = null
    private var lastStatus = ""

    fun isAlbum(url: String) = url == pageUrl

    /** [host] is the phone's address as seen by this TV. */
    fun show(host: String, cmd: JSONObject) {
        val base = "http://$host:${cmd.optInt("port")}"
        val nextPath = cmd.optString("nextPath")
        val item = JSONObject()
            .put("item", cmd.optString("item"))
            .put("video", cmd.optBoolean("video"))
            .put("url", base + cmd.optString("path"))
            .put("nextUrl", if (nextPath.isEmpty()) "" else base + nextPath)
        lastStatus = ""
        if (isActive && loaded) {
            run("albumShow($item)")
            return
        }
        pending = item
        if (!isActive) {
            isActive = true
            loaded = false
            openPage(pageUrl)
        }
    }

    fun control(action: String, value: Long) {
        if (isActive && loaded) run("albumControl(${JSONObject.quote(action)}, $value)")
    }

    fun onPageStarted(url: String) {
        if (isActive && !isAlbum(url)) close()
    }

    fun onPageFinished(url: String) {
        if (!isActive || !isAlbum(url)) return
        loaded = true
        pending?.let { run("albumShow($it)") }
        pending = null
        schedulePoll()
    }

    fun release() {
        isActive = false
        mainHandler.removeCallbacks(poll)
    }

    private fun close() {
        release()
        loaded = false
        pending = null
        sendStatus(JSONObject().put("type", "album_status").put("closed", true))
    }

    private fun schedulePoll() {
        mainHandler.removeCallbacks(poll)
        mainHandler.postDelayed(poll, POLL_MS)
    }

    private fun readStatus() {
        if (!isActive) return
        webView.evaluateJavascript("window.albumStatus && albumStatus()") { value ->
            if (!isActive) return@evaluateJavascript
            val text = try { JSONTokener(value).nextValue() as? String } catch (_: Exception) { null }
            if (text != null && text != lastStatus) {
                lastStatus = text
                sendStatus(JSONObject(text).put("type", "album_status"))
            }
            schedulePoll()
        }
    }

    private fun run(script: String) = webView.evaluateJavascript(script, null)
}
