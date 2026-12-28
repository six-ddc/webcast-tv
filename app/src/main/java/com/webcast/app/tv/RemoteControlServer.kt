package com.webcast.app.tv

import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.webcast.app.core.AppConfig
import com.webcast.app.core.AppMessage
import com.webcast.app.core.HttpExchange
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class RemoteControlServer(
    private val context: Context,
    private val fileRoutes: FileRoutes,
    val httpPort: Int = AppConfig.HTTP_PORT,
    val wsPort: Int = AppConfig.WS_PORT,
    private val onCommand: (client: Any, cmd: JSONObject) -> Unit,
    private val onClientCountChanged: (Int) -> Unit,
    private val onClientClosed: (client: Any) -> Unit,
    private val onMirrorRequested: (watching: Boolean, fast: Boolean) -> Unit,
    private val onFrameAcknowledged: () -> Unit
) : ScreenStreamer.Output {
    companion object {
        private const val TAG = "RemoteControlServer"
        private const val HTTP_TIMEOUT_MS = 30_000
        private val TEXT_PATTERN = Regex("\\{\\{(\\w+)\\}\\}")
        /** Stands for a message's argument until the page fills it in. */
        private const val ARGUMENT = "{0}"
    }

    /** Tracks frames sent to one watching phone until it acknowledges them. */
    private class Viewer {
        private val sentAt = ArrayDeque<Long>()
        @Volatile
        var networkMs = 0
            private set

        val pending: Int
            @Synchronized get() = sentAt.size

        @Synchronized
        fun onSent() {
            sentAt.addLast(System.nanoTime())
        }

        @Synchronized
        fun onAcknowledged() {
            val sent = sentAt.removeFirstOrNull() ?: return
            networkMs = ((System.nanoTime() - sent) / 1_000_000).toInt()
        }
    }

    private var wsServer: InternalWsServer? = null
    private val viewers = ConcurrentHashMap<WebSocket, Viewer>()
    private var httpServerSocket: ServerSocket? = null
    private val httpExecutor = Executors.newCachedThreadPool()
    @Volatile
    private var httpRunning = false

    fun start() {
        val server = InternalWsServer(InetSocketAddress(wsPort))
        server.isReuseAddr = true
        server.isTcpNoDelay = true
        server.start()
        wsServer = server

        httpRunning = true
        httpExecutor.execute {
            try {
                val ss = ServerSocket(httpPort)
                ss.reuseAddress = true
                httpServerSocket = ss
                while (httpRunning) {
                    val client = ss.accept()
                    httpExecutor.execute { handleHttpClient(client) }
                }
            } catch (e: Exception) {
                if (httpRunning) Log.e(TAG, "HTTP server error", e)
            }
        }
    }

    fun stop() {
        httpRunning = false
        try { httpServerSocket?.close() } catch (_: Exception) {}
        httpServerSocket = null
        try { wsServer?.stop(500) } catch (_: Exception) {}
        wsServer = null
    }

    fun broadcast(message: JSONObject) {
        try { wsServer?.broadcast(message.toString()) } catch (_: Exception) {}
    }

    override fun pendingFrames(): Int = viewers.values.maxOfOrNull { it.pending } ?: 0

    override fun networkMs(): Int = viewers.values.maxOfOrNull { it.networkMs } ?: 0

    override fun sendMessage(message: JSONObject) {
        val text = message.toString()
        for (conn in viewers.keys) {
            try { conn.send(text) } catch (_: Exception) {}
        }
    }

    override fun sendFrame(frame: ByteArray) {
        for ((conn, viewer) in viewers) {
            viewer.onSent()
            try { conn.send(frame) } catch (_: Exception) {}
        }
    }

    private fun setViewer(conn: WebSocket, watching: Boolean, fast: Boolean = false) {
        val removed = viewers.remove(conn) != null
        if (watching) viewers[conn] = Viewer()
        // Viewers that stay keep their stream when another one leaves.
        if (watching || (removed && viewers.isEmpty())) onMirrorRequested(watching, fast)
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = HTTP_TIMEOUT_MS
                val http = HttpExchange(s)
                when {
                    http.method == "GET" && http.path == "/" ->
                        http.respondHtml(webRemote(http.header("accept-language").orEmpty()))
                    http.path == AlbumPlayer.PATH && http.isLocal -> http.respondHtml(readAsset("album.html"))
                    !fileRoutes.handle(http) -> http.respondNotFound()
                }
            } catch (e: Exception) {
                Log.w(TAG, "HTTP request failed", e)
            }
        }
    }

    /** Fills in the texts in the browser's language, which may differ from the TV's. */
    private fun webRemote(acceptLanguage: String): String {
        val language = if (acceptLanguage.trim().startsWith("zh", ignoreCase = true)) "zh-CN" else "en"
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(language))
        val localized = context.createConfigurationContext(configuration)
        val messages = JSONObject()
        for (message in AppMessage.entries) messages.put(message.code, message.text(localized, ARGUMENT))
        return readAsset("remote.html")
            .replace("__WS_PORT__", wsPort.toString())
            .replace("__LANG__", language)
            .replace("__MESSAGES__", messages.toString().replace("</", "<\\/"))
            .replace(TEXT_PATTERN) { match -> webText(localized, match.groupValues[1]) }
    }

    private fun webText(localized: Context, name: String): String {
        val id = localized.resources.getIdentifier(name, "string", localized.packageName)
        return localized.getString(id)
    }

    private fun readAsset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    private inner class InternalWsServer(address: InetSocketAddress) : WebSocketServer(address) {
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            onClientCountChanged(connections.size)
            onCommand(conn, JSONObject().put("type", "request_state"))
        }
        override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
            setViewer(conn, false)
            onClientClosed(conn)
            onClientCountChanged(connections.size)
        }
        override fun onMessage(conn: WebSocket, message: String) {
            try {
                val cmd = JSONObject(message)
                when (cmd.optString("type")) {
                    "mirror" -> setViewer(conn, cmd.optString("codec") == "h264", cmd.optBoolean("fast"))
                    "mirror_ack" -> {
                        viewers[conn]?.onAcknowledged()
                        onFrameAcknowledged()
                    }
                    else -> onCommand(conn, cmd)
                }
            } catch (_: Exception) {}
        }
        override fun onError(conn: WebSocket?, ex: Exception) {
            Log.e(TAG, "WebSocket error", ex)
        }
        override fun onStart() {
            Log.i(TAG, "WebSocket server listening on port $wsPort")
        }
    }
}
