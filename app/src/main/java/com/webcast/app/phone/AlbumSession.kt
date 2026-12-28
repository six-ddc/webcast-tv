package com.webcast.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * What the TV shows from this phone's album. Outlives the album screen, so turning pages keeps
 * working while the phone is locked. Use on the main thread.
 */
object AlbumSession {

    data class Playback(val positionMs: Long = 0, val durationMs: Long = 0, val paused: Boolean = false)

    interface Listener {
        fun onAlbumChanged()
        /** The TV could not show an item. */
        fun onAlbumError(itemName: String)
    }

    private const val PHOTO_MS = 5000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val nextPage = Runnable { if (hasNext) show(index + 1) else setAutoAdvance(false) }
    private var context: Context? = null
    private var address: MediaServerService.Address? = null
    /** Distinguishes one list from the next, so the TV never mixes up their items. */
    private var generation = 0
    private var showing = false

    /** Read by the media server's threads. */
    @Volatile
    var items: List<AlbumItem> = emptyList()
        private set
    var index = -1
        private set
    var playback = Playback()
        private set
    var autoAdvance = false
        private set
    var listener: Listener? = null

    val current: AlbumItem? get() = items.getOrNull(index)
    val isActive: Boolean get() = current != null
    val hasPrevious: Boolean get() = index > 0
    val hasNext: Boolean get() = index in 0 until items.lastIndex

    fun start(context: Context, items: List<AlbumItem>, index: Int) {
        this.context = context.applicationContext
        if (items !== this.items) {
            this.items = items
            generation++
        }
        select(index)
        if (address == null) MediaServerService.start(context) else sendCurrent()
    }

    fun show(index: Int) {
        if (index !in items.indices) return
        select(index)
        sendCurrent()
    }

    fun togglePause() = control(if (playback.paused) "play" else "pause")

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0, playback.durationMs.coerceAtLeast(0))
        playback = playback.copy(positionMs = target)
        control("seek", target)
        listener?.onAlbumChanged()
    }

    fun setAutoAdvance(enabled: Boolean) {
        autoAdvance = enabled
        mainHandler.removeCallbacks(nextPage)
        if (enabled && current?.isVideo == false && showing) mainHandler.postDelayed(nextPage, PHOTO_MS)
        listener?.onAlbumChanged()
    }

    /** Stops showing the album and returns the TV to what it showed before. */
    fun stop() {
        if (!isActive) return
        control("close")
        end()
    }

    fun onServerReady(address: MediaServerService.Address) {
        this.address = address
        sendCurrent()
    }

    fun onServerStopped(token: String) {
        // A server that ended earlier must not end the session that replaced it.
        if (address?.token == token) end()
    }

    /** Handles progress and errors reported by the TV. */
    fun onTvStatus(status: JSONObject) {
        if (!isActive) return
        if (status.optBoolean("closed")) {
            end()
            return
        }
        if (status.optString("item") != itemKey()) return
        val error = status.optBoolean("error")
        if (status.optBoolean("ready") && !showing) {
            showing = true
            if (autoAdvance && current?.isVideo == false) mainHandler.postDelayed(nextPage, PHOTO_MS)
        }
        playback = Playback(
            positionMs = status.optLong("position"),
            durationMs = status.optLong("duration"),
            paused = status.optBoolean("paused")
        )
        listener?.onAlbumChanged()
        if (error) {
            listener?.onAlbumError(current?.name.orEmpty())
        }
        if (autoAdvance && (error || status.optBoolean("ended"))) {
            mainHandler.removeCallbacks(nextPage)
            mainHandler.post(nextPage)
        }
    }

    private fun select(next: Int) {
        mainHandler.removeCallbacks(nextPage)
        index = next
        showing = false
        playback = Playback(durationMs = items[next].durationMs)
        listener?.onAlbumChanged()
    }

    private fun sendCurrent() {
        val item = current ?: return
        val target = address ?: return
        val following = items.getOrNull(index + 1)?.takeIf { !it.isVideo }
        RemoteSessionManager.wsClient.send(
            JSONObject()
                .put("type", "album_show")
                .put("port", target.port)
                .put("item", itemKey())
                .put("path", target.pathOf(generation, index))
                .put("video", item.isVideo)
                .put("nextPath", if (following != null) target.pathOf(generation, index + 1) else "")
        )
    }

    private fun itemKey() = "$generation-$index"

    private fun control(action: String, value: Long = 0) {
        RemoteSessionManager.wsClient.send(
            JSONObject().put("type", "album_control").put("action", action).put("value", value)
        )
    }

    private fun end() {
        mainHandler.removeCallbacks(nextPage)
        index = -1
        items = emptyList()
        address = null
        autoAdvance = false
        listener?.onAlbumChanged()
        context?.let { MediaServerService.stop(it) }
    }
}
