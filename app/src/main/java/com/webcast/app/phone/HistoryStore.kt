package com.webcast.app.phone

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.webcast.app.R
import org.json.JSONArray
import org.json.JSONObject

/** Pages and TV files opened from this phone, newest first. Use on the main thread. */
class HistoryStore private constructor(context: Context) {

    data class Entry(val url: String, val title: String, val openedAt: Long, val favorite: Boolean) {
        /** The TV file this entry opens, or null for a web page. */
        val fileName: String? get() = if (url.startsWith(FILE_PREFIX)) url.removePrefix(FILE_PREFIX) else null

        fun source(context: Context): String =
            if (fileName != null) context.getString(R.string.tv_files) else hostOf(url)
    }

    companion object {
        private const val FILE_PREFIX = "tvfile:"
        private const val KEY_ENTRIES = "entries"
        private const val MAX_ENTRIES = 300
        private const val TITLE_WAIT_MS = 30_000L
        private var instance: HistoryStore? = null

        fun get(context: Context): HistoryStore =
            instance ?: HistoryStore(context.applicationContext).also { instance = it }

        fun fileUrl(name: String) = FILE_PREFIX + name

        fun hostOf(url: String): String = Uri.parse(url).host?.removePrefix("www.") ?: url

        /** The history key for what the TV is showing. */
        fun urlOf(state: JSONObject): String {
            val file = state.optString("file")
            return if (file.isNotEmpty()) fileUrl(file) else state.optString("url")
        }
    }

    private val preferences = context.getSharedPreferences("history", Context.MODE_PRIVATE)
    private var pendingUrl: String? = null
    private var pendingSince = 0L

    var entries: List<Entry> = load()
        private set

    fun find(url: String): Entry? = entries.firstOrNull { it.url == url }

    /** Records an opened page. Its title arrives later through [onTvState]. */
    fun add(url: String, title: String? = null) {
        val old = find(url)
        val entry = Entry(url, title ?: old?.title ?: hostOf(url), System.currentTimeMillis(), old?.favorite ?: false)
        save(listOf(entry) + entries.filter { it.url != url })
        pendingUrl = url
        pendingSince = SystemClock.elapsedRealtime()
    }

    /** Takes the first title after opening, which also covers addresses that redirect. */
    fun onTvState(state: JSONObject) {
        val url = pendingUrl ?: return
        if (SystemClock.elapsedRealtime() - pendingSince > TITLE_WAIT_MS) {
            pendingUrl = null
            return
        }
        val title = state.optString("title").trim()
        if (title.isEmpty() || title.startsWith("http")) return
        save(entries.map { if (it.url == url) it.copy(title = title) else it })
        pendingUrl = null
    }

    fun setFavorite(url: String, title: String, favorite: Boolean) {
        if (find(url) == null) {
            save(listOf(Entry(url, title, System.currentTimeMillis(), favorite)) + entries)
        } else {
            save(entries.map { if (it.url == url) it.copy(favorite = favorite) else it })
        }
    }

    fun remove(url: String) = save(entries.filter { it.url != url })

    /** Favorites stay. */
    fun clear() = save(entries.filter { it.favorite })

    private fun save(next: List<Entry>) {
        val recent = next.filter { !it.favorite }.take(MAX_ENTRIES).toSet()
        entries = next.filter { it.favorite || it in recent }
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("url", entry.url)
                    .put("title", entry.title)
                    .put("openedAt", entry.openedAt)
                    .put("favorite", entry.favorite)
            )
        }
        preferences.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    private fun load(): List<Entry> = try {
        val array = JSONArray(preferences.getString(KEY_ENTRIES, "[]"))
        List(array.length()) { i ->
            val json = array.getJSONObject(i)
            Entry(
                url = json.getString("url"),
                title = json.getString("title"),
                openedAt = json.getLong("openedAt"),
                favorite = json.optBoolean("favorite")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}
