package com.webcast.app.tv

import android.content.Context
import android.util.Log
import com.webcast.app.core.AppConfig
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class RemoteControlServer(
    private val context: Context,
    val httpPort: Int = AppConfig.HTTP_PORT,
    val wsPort: Int = AppConfig.WS_PORT,
    private val onCommand: (client: Any, cmd: JSONObject) -> Unit,
    private val onClientCountChanged: (Int) -> Unit,
    private val onClientClosed: (client: Any) -> Unit,
    private val onMirrorRequested: (watching: Boolean) -> Unit,
    private val onFrameAcknowledged: () -> Unit
) : ScreenStreamer.Output {
    companion object {
        private const val TAG = "RemoteControlServer"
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

    fun broadcastState(state: JSONObject) {
        try { wsServer?.broadcast(state.toString()) } catch (_: Exception) {}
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

    private fun setViewer(conn: WebSocket, watching: Boolean) {
        val removed = viewers.remove(conn) != null
        if (watching) viewers[conn] = Viewer()
        // Viewers that stay keep their stream when another one leaves.
        if (watching || (removed && viewers.isEmpty())) onMirrorRequested(watching)
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            try {
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                var line: String?
                while (reader.readLine().also { line = it } != null && !line.isNullOrEmpty()) {}

                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                val out = s.getOutputStream()
                if (path == "/" || path.startsWith("/?")) {
                    val html = context.assets.open("remote.html").bufferedReader().use { it.readText() }
                        .replace("__WS_PORT__", wsPort.toString())
                    val body = html.toByteArray(Charsets.UTF_8)
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
                    out.write(headers.toByteArray(Charsets.US_ASCII))
                    out.write(body)
                    out.flush()
                } else {
                    val body = "Not Found".toByteArray(Charsets.UTF_8)
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    out.write(body)
                    out.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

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
                    "mirror" -> setViewer(conn, cmd.optString("codec") == "h264")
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
