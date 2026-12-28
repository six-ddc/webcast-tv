package com.webcast.app.core

import android.net.Uri
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** One HTTP request on a connection that closes after the response. */
class HttpExchange(socket: Socket) {

    companion object {
        private const val MAX_LINE = 16 * 1024
    }

    val body: InputStream = BufferedInputStream(socket.getInputStream(), 64 * 1024)
    val out: OutputStream = socket.getOutputStream()
    val isLocal: Boolean = socket.inetAddress.isLoopbackAddress
    val method: String
    val uri: Uri
    private val headers = mutableMapOf<String, String>()

    init {
        val request = readLine().split(" ")
        method = request.getOrNull(0).orEmpty()
        uri = Uri.parse(request.getOrNull(1) ?: "/")
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            headers[line.substringBefore(":").trim().lowercase()] = line.substringAfter(":").trim()
        }
    }

    val path: String get() = uri.path.orEmpty()

    /** Other sites cannot make a browser send this header, so only our remotes can change files. */
    val isFromRemote: Boolean get() = headers["x-webcast"] == "1"

    val contentLength: Long get() = headers["content-length"]?.toLongOrNull() ?: 0L

    fun header(name: String): String? = headers[name]

    fun query(name: String): String = uri.getQueryParameter(name).orEmpty()

    fun respondHtml(html: String) = respond("200 OK", "text/html; charset=utf-8", html)

    fun respondJson(json: JSONObject) = respond("200 OK", "application/json; charset=utf-8", json.toString())

    fun respondNotFound() = respond("404 Not Found", "text/plain; charset=utf-8", "Not Found")

    /** Sends [channel], or the part the player asked for, so that seeking works. */
    fun respondMedia(channel: FileChannel, length: Long, type: String) {
        val range = parseRange(headers["range"], length)
        val first = range?.first ?: 0L
        var remaining = if (range == null) length else range.last - range.first + 1
        val extra = "Accept-Ranges: bytes\r\n" +
            if (range == null) "" else "Content-Range: bytes ${range.first}-${range.last}/$length\r\n"
        writeHead(if (range == null) "200 OK" else "206 Partial Content", type, remaining, extra)
        if (method == "HEAD") return
        channel.position(first)
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val target = ByteBuffer.wrap(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            val read = channel.read(target)
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        out.flush()
    }

    /** Supports the single "bytes=start-end" and "bytes=start-" forms that browsers use for media. */
    private fun parseRange(header: String?, length: Long): LongRange? {
        val spec = header?.removePrefix("bytes=") ?: return null
        val start = spec.substringBefore("-").toLongOrNull() ?: return null
        val end = (spec.substringAfter("-").toLongOrNull() ?: (length - 1)).coerceAtMost(length - 1)
        return if (start in 0..end) start..end else null
    }

    private fun writeHead(status: String, type: String, length: Long, extra: String = "") {
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\n" +
            "Cache-Control: no-cache\r\nConnection: close\r\n$extra\r\n"
        out.write(head.toByteArray(Charsets.US_ASCII))
    }

    fun respondBytes(type: String, bytes: ByteArray) = respond("200 OK", type, bytes)

    private fun respond(status: String, type: String, text: String) =
        respond(status, type, text.toByteArray(Charsets.UTF_8))

    private fun respond(status: String, type: String, bytes: ByteArray) {
        writeHead(status, type, bytes.size.toLong())
        out.write(bytes)
        out.flush()
    }

    private fun readLine(): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = body.read()
            if (byte < 0 || byte == '\n'.code) break
            if (line.size() >= MAX_LINE) throw IOException("Header line too long")
            line.write(byte)
        }
        return line.toString("UTF-8").trimEnd('\r')
    }
}
