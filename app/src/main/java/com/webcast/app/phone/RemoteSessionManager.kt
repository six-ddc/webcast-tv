package com.webcast.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import com.webcast.app.R
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.discovery.LanDiscoveryScanner
import org.json.JSONObject

/**
 * Application-scoped session holder so rotating the phone (Portrait <-> Landscape)
 * or resizing split-screen windows never drops the WebSocket connection or discovered TVs.
 */
object RemoteSessionManager {

    interface UiObserver {
        /** [label] is a string resource. */
        fun onConnectionChanged(connected: Boolean, @StringRes label: Int) = Unit
        fun onTvStateUpdated(state: JSONObject) = Unit
        fun onDevicesUpdated(devices: List<DiscoveredTv>) = Unit
        fun onNotice(notice: JSONObject) = Unit
        fun onFilesChanged() = Unit
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var initialized = false
    private var scanner: LanDiscoveryScanner? = null
    private var historyStore: HistoryStore? = null

    val discoveredTvs = linkedMapOf<String, DiscoveredTv>()
    var isConnected: Boolean = false
        private set
    var statusLabel: Int = R.string.status_searching
        private set
    var lastTvState: JSONObject? = null
        private set

    private var observer: UiObserver? = null

    /** Called on the network thread, in the order the TV sent the data. */
    interface MirrorListener {
        fun onMirrorMessage(message: JSONObject)
        fun onMirrorFrame(frame: ByteArray)
    }

    @Volatile
    var mirrorListener: MirrorListener? = null

    val wsClient = TvWebSocketClient(
        onStatusChanged = { connected, label ->
            mainHandler.post {
                isConnected = connected
                statusLabel = label
                observer?.onConnectionChanged(connected, label)
            }
        },
        onStateReceived = { state ->
            mainHandler.post {
                lastTvState = state
                historyStore?.onTvState(state)
                observer?.onTvStateUpdated(state)
            }
        },
        onNotice = { json ->
            mainHandler.post {
                if (json.optString("type") == "notice") {
                    observer?.onNotice(json)
                } else {
                    observer?.onFilesChanged()
                }
            }
        },
        onAlbumStatus = { status -> mainHandler.post { AlbumSession.onTvStatus(status) } },
        onMirrorMessage = { mirrorListener?.onMirrorMessage(it) },
        onMirrorFrame = { mirrorListener?.onMirrorFrame(it) }
    )

    fun ensureInitialized(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
        historyStore = HistoryStore.get(appCtx)
        scanner = LanDiscoveryScanner(appCtx) { tv ->
            mainHandler.post {
                discoveredTvs[tv.endpoint] = tv
                observer?.onDevicesUpdated(discoveredTvs.values.toList())
                if (!wsClient.isConnected) {
                    wsClient.connect(tv.endpoint, tv.name)
                }
            }
        }
    }

    fun attachObserver(ui: UiObserver) {
        observer = ui
        ui.onConnectionChanged(isConnected, statusLabel)
        ui.onDevicesUpdated(discoveredTvs.values.toList())
        lastTvState?.let { ui.onTvStateUpdated(it) }
        scanner?.start()
        scanner?.triggerImmediateProbe()
    }

    fun detachObserver(ui: UiObserver) {
        if (observer === ui) {
            observer = null
            scanner?.stop()
        }
    }

    fun rescan() {
        scanner?.start()
        scanner?.triggerImmediateProbe()
    }
}
