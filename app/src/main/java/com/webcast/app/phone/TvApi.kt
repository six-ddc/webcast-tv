package com.webcast.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.webcast.app.core.AppConfig
import com.webcast.app.core.AppMessage
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A failure that can be shown to the person. */
class TvError private constructor(
    val missingBytes: Long,
    private val describe: (Context) -> String
) : Exception() {

    constructor(message: AppMessage) : this(0L, { message.text(it) })

    /** An error reported by the TV. */
    constructor(response: JSONObject) : this(
        response.optLong("missing"),
        { AppMessage.read(it, response, "error") }
    )

    fun text(context: Context): String = describe(context)
}

data class TvFile(val name: String, val size: Long, val kind: String, val modifiedAt: Long)

/** A file after sending. The TV may have changed its name to avoid a duplicate. */
data class SentFile(val name: String, val kind: String) {
    val canOpen: Boolean get() = kind == "web" || kind == "image" || kind == "video"
}

data class TvStorage(val free: Long, val total: Long, val files: List<TvFile>) {
    val shared: Long get() = files.sumOf { it.size }
}

/** Calls the TV's file endpoints. */
object TvApi {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun list(result: (Result<TvStorage>) -> Unit) = async(result) {
        val json = execute(request(url("files")).get().build())
        val now = System.currentTimeMillis()
        val array = json.getJSONArray("files")
        TvStorage(
            free = json.getLong("free"),
            total = json.getLong("total"),
            files = List(array.length()) { i ->
                val file = array.getJSONObject(i)
                TvFile(
                    name = file.getString("name"),
                    size = file.getLong("size"),
                    kind = file.getString("kind"),
                    modifiedAt = now - file.getLong("ageMs")
                )
            }
        )
    }

    fun open(name: String, result: (Result<Unit>) -> Unit) = async(result) { post("open", name) }

    fun install(name: String, result: (Result<Unit>) -> Unit) = async(result) { post("install", name) }

    fun delete(names: List<String>, result: (Result<Unit>) -> Unit) = async(result) {
        names.forEach { post("delete", it) }
    }

    /** Blocking. Throws [TvError] if the file does not fit. */
    fun checkSpace(name: String, size: Long) {
        val target = url("files", "check").newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("size", size.toString())
            .build()
        execute(request(target).post(emptyBody()).build())
    }

    /** Blocking. Throws [TvError] if the TV cannot install an APK of this size now. */
    fun checkInstall(size: Long) {
        val target = url("install", "check").newBuilder().addQueryParameter("size", size.toString()).build()
        execute(request(target).post(emptyBody()).build())
    }

    /** Blocking. Streams an APK into the TV's installer without saving it. */
    fun installNow(name: String, body: RequestBody, onCall: (Call) -> Unit) {
        val target = url("install").newBuilder().addQueryParameter("name", name).build()
        execute(request(target).post(body).build(), onCall)
    }

    /** Blocking. Returns the file as the TV saved it. [onCall] receives the call so that it can be cancelled. */
    fun upload(name: String, body: RequestBody, onCall: (Call) -> Unit): SentFile {
        val target = url("files").newBuilder().addQueryParameter("name", name).build()
        val file = execute(request(target).post(body).build(), onCall).getJSONObject("file")
        return SentFile(file.getString("name"), file.getString("kind"))
    }

    /** Blocking. */
    fun openNow(name: String) = post("open", name)

    private fun post(action: String, name: String) {
        val target = url("files", action).newBuilder().addQueryParameter("name", name).build()
        execute(request(target).post(emptyBody()).build())
    }

    private fun emptyBody() = ByteArray(0).toRequestBody()

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("X-WebCast", "1")

    private fun url(vararg path: String): HttpUrl {
        val host = RemoteSessionManager.wsClient.currentEndpoint?.substringBeforeLast(":")
            ?: throw TvError(AppMessage.NOT_CONNECTED)
        return HttpUrl.Builder().scheme("http").host(host).port(AppConfig.HTTP_PORT)
            .apply { path.forEach { addPathSegment(it) } }
            .build()
    }

    private fun execute(request: Request, onCall: (Call) -> Unit = {}): JSONObject {
        val call = client.newCall(request)
        onCall(call)
        call.execute().use { response ->
            if (response.code == 404) throw TvError(AppMessage.TV_OUTDATED)
            val json = JSONObject(response.body?.string().orEmpty())
            if (json.has("error")) throw TvError(json)
            return json
        }
    }

    private fun <T> async(result: (Result<T>) -> Unit, work: () -> T) {
        executor.execute {
            val outcome = runCatching(work).recoverCatching { throw readable(it) }
            mainHandler.post { result(outcome) }
        }
    }

    fun readable(error: Throwable): TvError = when (error) {
        is TvError -> error
        is IOException -> TvError(AppMessage.TV_UNREACHABLE)
        else -> TvError(AppMessage.TV_FAILED)
    }
}
