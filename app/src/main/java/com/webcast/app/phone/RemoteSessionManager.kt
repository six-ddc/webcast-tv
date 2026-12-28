package com.webcast.app.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.discovery.LanDiscoveryScanner
import org.json.JSONObject

/**
 * Application-scoped session holder so rotating the phone (Portrait <-> Landscape)
 * or resizing split-screen windows never drops the WebSocket connection or discovered TVs.
 */
object RemoteSessionManager {

    interface UiObserver {
        fun onConnectionChanged(connected: Boolean, label: String)
        fun onTvStateUpdated(state: JSONObject)
        fun onDevicesUpdated(devices: List<DiscoveredTv>)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var initialized = false
    private var scanner: LanDiscoveryScanner? = null

    val discoveredTvs = linkedMapOf<String, DiscoveredTv>()
    var isConnected: Boolean = false
        private set
    var statusLabel: String = "正在搜寻局域网电视..."
        private set
    var lastTvState: JSONObject? = null
        private set

    private var observer: UiObserver? = null

    /** Receives decoded TV frames on the main thread. */
    @Volatile
    var frameListener: ((Bitmap) -> Unit)? = null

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
                observer?.onTvStateUpdated(state)
            }
        },
        onFrameReceived = { bytes ->
            if (frameListener != null) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bitmap ->
                    mainHandler.post { frameListener?.invoke(bitmap) }
                }
            }
        }
    )

    fun ensureInitialized(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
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
