package com.webcast.app.tv

import android.text.TextUtils
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** HTTP endpoints for sending, listing and using files on the TV. */
class FileRoutes(
    private val store: FileStore,
    private val actions: Actions
) {
    interface Actions {
        /** Throws [UserError] when the TV cannot do it right now. */
        fun openFile(file: File)
        fun installFile(file: File)
        fun onFileReceived(file: File)
        fun onFilesChanged()
    }

    /** Returns false if the request is not about files. */
    fun handle(http: HttpExchange): Boolean {
        val path = http.path
        when {
            path == "/files" || path.startsWith("/files/") -> {
                if (!http.isFromRemote) http.respondNotFound() else http.respondJson(run(http, path))
            }
            // Only this TV's own browser may read file contents.
            path == "/view" && http.isLocal -> respondViewer(http)
            path == "/media" && http.isLocal -> respondMedia(http)
            else -> return false
        }
        return true
    }

    private fun run(http: HttpExchange, path: String): JSONObject = try {
        when {
            http.method == "GET" && path == "/files" -> describe()
            http.method != "POST" -> throw UserError("不支持这个操作")
            path == "/files" -> {
                val file = store.receive(http.query("name"), http.contentLength, http.body)
                actions.onFileReceived(file)
                actions.onFilesChanged()
                ok().put("file", describe(file))
            }
            path == "/files/check" -> {
                store.checkSpace(http.query("name"), http.query("size").toLongOrNull() ?: 0L)
                ok()
            }
            else -> {
                val file = store.find(http.query("name")) ?: throw UserError("电视上没有这个文件了")
                when (path) {
                    "/files/open" -> actions.openFile(file)
                    "/files/install" -> actions.installFile(file)
                    "/files/delete" -> {
                        if (!file.delete()) throw UserError("删除失败，请重试")
                        actions.onFilesChanged()
                    }
                    else -> throw UserError("不支持这个操作")
                }
                ok()
            }
        }
    } catch (e: UserError) {
        JSONObject().put("error", e.message).put("missing", e.missingBytes)
    } catch (e: Exception) {
        Log.e("FileRoutes", "Request failed: $path", e)
        JSONObject().put("error", "电视处理失败，请重试")
    }

    private fun ok() = JSONObject().put("ok", true)

    private fun describe(): JSONObject = JSONObject()
        .put("free", store.freeBytes)
        .put("total", store.totalBytes)
        .put("files", JSONArray(store.list().map { describe(it) }))

    private fun describe(file: File): JSONObject = JSONObject()
        .put("name", file.name)
        .put("size", file.length())
        .put("kind", kindOf(file.name).name.lowercase())
        .put("ageMs", (System.currentTimeMillis() - file.lastModified()).coerceAtLeast(0L))

    private fun respondViewer(http: HttpExchange) {
        val file = store.find(http.query("name"))
        if (file == null) {
            http.respondNotFound()
            return
        }
        val title = TextUtils.htmlEncode(file.name)
        val source = "/media?name=${android.net.Uri.encode(file.name)}"
        val element = if (kindOf(file.name) == Kind.VIDEO) {
            "<video src=\"$source\" controls autoplay></video>"
        } else {
            "<img src=\"$source\" alt=\"$title\">"
        }
        http.respondHtml(
            "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width\"><title>$title</title>" +
                "<style>html,body{margin:0;height:100%;background:#000}" +
                "img,video{width:100%;height:100%;object-fit:contain;display:block}</style>" +
                "</head><body>$element</body></html>"
        )
    }

    private fun respondMedia(http: HttpExchange) {
        val file = store.find(http.query("name"))
        if (file == null) {
            http.respondNotFound()
            return
        }
        val length = file.length()
        val range = parseRange(http.header("range"), length)
        val first = range?.first ?: 0L
        val count = if (range == null) length else range.last - range.first + 1
        val extra = "Accept-Ranges: bytes\r\n" +
            if (range == null) "" else "Content-Range: bytes ${range.first}-${range.last}/$length\r\n"
        http.writeHead(if (range == null) "200 OK" else "206 Partial Content", mimeOf(file.name), count, extra)
        RandomAccessFile(file, "r").use { input ->
            input.seek(first)
            val buffer = ByteArray(64 * 1024)
            var remaining = count
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) break
                http.out.write(buffer, 0, read)
                remaining -= read
            }
        }
        http.out.flush()
    }

    /** Supports the single "bytes=start-end" and "bytes=start-" forms that browsers use for media. */
    private fun parseRange(header: String?, length: Long): LongRange? {
        val spec = header?.removePrefix("bytes=") ?: return null
        val start = spec.substringBefore("-").toLongOrNull() ?: return null
        val end = (spec.substringAfter("-").toLongOrNull() ?: (length - 1)).coerceAtMost(length - 1)
        return if (start in 0..end) start..end else null
    }
}
