package com.webcast.app.tv

import android.content.Context
import android.net.Uri
import android.util.Log
import com.webcast.app.core.AppConfig
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class RemoteControlServer(
    private val context: Context,
    private val apkInstaller: ApkInstaller,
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
        private const val HTTP_TIMEOUT_MS = 30_000
        private const val MAX_HEADER_LINE = 16 * 1024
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
                s.soTimeout = HTTP_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
                val request = readLine(input).split(" ")
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input)
                    if (line.isEmpty()) break
                    headers[line.substringBefore(":").trim().lowercase()] = line.substringAfter(":").trim()
                }
                val method = request.getOrNull(0)
                val uri = Uri.parse(request.getOrNull(1) ?: "/")
                val out = s.getOutputStream()
                // Browsers cannot send this header from other sites, so web pages cannot push APKs.
                val fromRemote = headers["x-webcast"] == "1"
                when {
                    method == "GET" && uri.path == "/" -> {
                        val html = context.assets.open("remote.html").bufferedReader().use { it.readText() }
                            .replace("__WS_PORT__", wsPort.toString())
                        respond(out, "200 OK", "text/html", html)
                    }
                    method == "POST" && uri.path == "/apk/prepare" && fromRemote ->
                        respondResult(out, apkInstaller.prepare())
                    method == "POST" && uri.path == "/apk" && fromRemote -> {
                        val length = headers["content-length"]?.toLongOrNull() ?: 0L
                        val name = uri.getQueryParameter("name") ?: "安装包"
                        respondResult(out, apkInstaller.receive(name, length, input))
                    }
                    else -> respond(out, "404 Not Found", "text/plain", "Not Found")
                }
            } catch (e: Exception) {
                Log.w(TAG, "HTTP request failed", e)
            }
        }
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0 || byte == '\n'.code) break
            if (line.size() >= MAX_HEADER_LINE) throw IOException("Header line too long")
            line.write(byte)
        }
        return line.toString("UTF-8").trimEnd('\r')
    }

    private fun respondResult(out: OutputStream, error: String?) {
        val json = if (error == null) JSONObject().put("ok", true) else JSONObject().put("error", error)
        respond(out, "200 OK", "application/json", json.toString())
    }

    private fun respond(out: OutputStream, status: String, type: String, text: String) {
        val body = text.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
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
