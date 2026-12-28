package com.webcast.app.tv

import android.content.Context
import android.net.Uri
import android.text.TextUtils
import android.util.Log
import com.webcast.app.core.AppMessage
import com.webcast.app.core.HttpExchange
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** HTTP endpoints for sending, listing and using files on the TV. */
class FileRoutes(
    private val context: Context,
    private val store: FileStore,
    private val actions: Actions
) {
    interface Actions {
        /** Throws [UserError] when the TV cannot do it right now. */
        fun openFile(file: File)
        fun installFile(file: File)
        fun checkInstall()
        fun installStream(name: String, size: Long, input: InputStream)
        fun onPlaybackFailed(name: String)
        fun onFileReceived(file: File)
        fun onFilesChanged()
    }

    private companion object {
        const val PLAYER_SCRIPT = "<script>document.querySelector('video').onerror=function(){" +
            "fetch('/view/failed?name='+encodeURIComponent(document.title),{method:'POST'})}</script>"
    }

    /** Returns false if the request is not about files. */
    fun handle(http: HttpExchange): Boolean {
        val path = http.path
        when {
            path == "/files" || path.startsWith("/files/") || path == "/install" || path == "/install/check" -> {
                if (!http.isFromRemote) http.respondNotFound() else http.respondJson(run(http, path))
            }
            // Only this TV's own browser may read file contents.
            path == "/view" && http.isLocal -> respondViewer(http)
            path == "/view/failed" && http.isLocal && http.method == "POST" -> {
                actions.onPlaybackFailed(http.query("name"))
                http.respondJson(ok())
            }
            path == "/media" && http.isLocal -> respondMedia(http)
            else -> return false
        }
        return true
    }

    private fun run(http: HttpExchange, path: String): JSONObject = try {
        when {
            http.method == "GET" && path == "/files" -> describe()
            http.method != "POST" -> throw UserError(AppMessage.UNSUPPORTED_ACTION)
            path == "/files" -> {
                val file = store.receive(
                    http.query("name"), http.contentLength, http.body, replace = http.query("replace") == "1"
                )
                actions.onFileReceived(file)
                actions.onFilesChanged()
                ok().put("file", describe(file))
            }
            path == "/install/check" -> {
                store.checkBytes(http.query("size").toLongOrNull() ?: 0L)
                actions.checkInstall()
                ok()
            }
            path == "/install" -> {
                actions.installStream(http.query("name"), http.contentLength, http.body)
                ok()
            }
            path == "/files/check" -> {
                store.checkSpace(http.query("name"), http.query("size").toLongOrNull() ?: 0L)
                ok()
            }
            else -> {
                val file = store.find(http.query("name")) ?: throw UserError(AppMessage.FILE_GONE)
                when (path) {
                    "/files/open" -> actions.openFile(file)
                    "/files/install" -> actions.installFile(file)
                    "/files/delete" -> {
                        if (!file.delete()) throw UserError(AppMessage.DELETE_FAILED)
                        actions.onFilesChanged()
                    }
                    else -> throw UserError(AppMessage.UNSUPPORTED_ACTION)
                }
                ok()
            }
        }
    } catch (e: UserError) {
        e.reason.writeTo(JSONObject(), context, "error", e.argument).put("missing", e.missingBytes)
    } catch (e: Exception) {
        Log.e("FileRoutes", "Request failed: $path", e)
        AppMessage.TV_FAILED.writeTo(JSONObject(), context, "error")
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

    /** A page that shows one saved image or video. */
    private fun respondViewer(http: HttpExchange) {
        val name = http.query("name")
        if (store.find(name) == null) {
            http.respondNotFound()
            return
        }
        val title = TextUtils.htmlEncode(name)
        val source = "/media?name=${Uri.encode(name)}"
        val element = if (kindOf(name) == Kind.VIDEO) {
            "<video src=\"$source\" controls autoplay></video>$PLAYER_SCRIPT"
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
        file.inputStream().use { http.respondMedia(it.channel, file.length(), mimeOf(file.name)) }
    }
}
