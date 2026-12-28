package com.webcast.app.phone

import com.webcast.app.core.AppConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class TvWebSocketClient(
    private val onStatusChanged: (connected: Boolean, label: String) -> Unit,
    private val onStateReceived: (JSONObject) -> Unit,
    private val onInstallStatus: (String) -> Unit,
    private val onMirrorMessage: (JSONObject) -> Unit,
    private val onMirrorFrame: (ByteArray) -> Unit
) {
    private companion object {
        const val MIRROR_ACK = "{\"type\":\"mirror_ack\"}"
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .socketFactory(NoDelaySocketFactory)
        .connectTimeout(4, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    @Volatile
    var isConnected: Boolean = false
        private set
    @Volatile
    var currentEndpoint: String? = null
        private set

    fun connect(hostPort: String, displayName: String? = null) {
        val normalized = if (hostPort.contains(":")) hostPort else "$hostPort:${AppConfig.WS_PORT}"
        if (isConnected && currentEndpoint == normalized) return
        disconnect()
        currentEndpoint = normalized
        val labelName = displayName?.ifBlank { normalized } ?: normalized
        val request = Request.Builder().url("ws://$normalized").build()
        onStatusChanged(false, "正在连接 $labelName ...")

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnected = true
                onStatusChanged(true, "已连接 · $labelName")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type")
                    when {
                        type == "state" -> onStateReceived(json)
                        type == "install_status" -> onInstallStatus(json.optString("message"))
                        type.startsWith("mirror_") -> onMirrorMessage(json)
                    }
                } catch (_: Exception) {}
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send(MIRROR_ACK)
                onMirrorFrame(bytes.toByteArray())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                onStatusChanged(false, "连接已断开，正在重连...")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected = false
                onStatusChanged(false, "正在搜寻局域网电视...")
            }
        })
    }

    fun disconnect() {
        isConnected = false
        currentEndpoint = null
        webSocket?.close(1000, "Client disconnect")
        webSocket = null
    }

    fun send(payload: JSONObject): Boolean = webSocket?.send(payload.toString()) == true

    fun openUrl(url: String) = send(JSONObject().put("type", "open_url").put("url", url))
    fun moveCursor(dx: Float, dy: Float) = send(JSONObject().put("type", "cursor_move").put("dx", dx).put("dy", dy))
    fun clickCursor() = send(JSONObject().put("type", "cursor_click"))
    fun rightClickCursor() = send(JSONObject().put("type", "cursor_right_click"))
    fun startDrag() = send(JSONObject().put("type", "drag_start"))
    fun endDrag() = send(JSONObject().put("type", "drag_end"))
    fun scroll(dx: Float, dy: Float) = send(JSONObject().put("type", "scroll").put("dx", dx).put("dy", dy))
    fun inputText(text: String, submit: Boolean) = send(
        JSONObject().put("type", "input_text").put("text", text).put("submit", submit)
    )
    fun sendKey(key: String) = send(JSONObject().put("type", "key").put("key", key))
    fun setMirrorEnabled(enabled: Boolean) = send(JSONObject().put("type", "mirror").put("codec", if (enabled) "h264" else "off"))
    fun sendNav(action: String) = send(JSONObject().put("type", "nav").put("action", action))
}
