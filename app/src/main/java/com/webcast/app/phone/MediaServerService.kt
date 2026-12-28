package com.webcast.app.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import android.util.LruCache
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.webcast.app.R
import com.webcast.app.core.HttpExchange
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Serves the photos and videos of [AlbumSession] to the TV, under a random address. Runs in the
 * foreground so that they keep playing while the phone is locked.
 */
class MediaServerService : Service() {

    data class Address(val port: Int, val token: String) {
        fun pathOf(generation: Int, index: Int) = "/album/$token/$generation/$index"
    }

    companion object {
        private const val TAG = "MediaServerService"
        private const val CHANNEL_ID = "album"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_STOP = "com.webcast.app.STOP_ALBUM"
        private const val READ_TIMEOUT_MS = 30_000
        /** How long a paused video or an unchanged photo stays available. */
        private const val IDLE_LIMIT_MS = 30 * 60_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MediaServerService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MediaServerService::class.java))
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool()
    private val activeRequests = AtomicInteger(0)
    private val stopWhenIdle = Runnable { AlbumSession.stop() }
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var server: ServerSocket? = null
    private val token = newToken()
    /** Photos already converted for the TV, by path. */
    private val photos = LruCache<String, ByteArray>(4)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        // Android requires this call after every foreground start, even when stopping right away.
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        if (intent?.action == ACTION_STOP || !AlbumSession.isActive) {
            AlbumSession.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val socket = server ?: startServer()
            keepAwake()
            restartIdleTimer()
            AlbumSession.onServerReady(Address(socket.localPort, token))
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start serving", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stopWhenIdle)
        try { server?.close() } catch (_: Exception) {}
        server = null
        executor.shutdownNow()
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
        AlbumSession.onServerStopped(token)
    }

    private fun startServer(): ServerSocket {
        val socket = ServerSocket(0)
        server = socket
        executor.execute {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    executor.execute { serve(client) }
                } catch (e: Exception) {
                    if (!socket.isClosed) Log.w(TAG, "Cannot accept a connection", e)
                }
            }
        }
        return socket
    }

    private fun serve(socket: Socket) {
        activeRequests.incrementAndGet()
        mainHandler.post { mainHandler.removeCallbacks(stopWhenIdle) }
        try {
            socket.use {
                it.soTimeout = READ_TIMEOUT_MS
                respond(HttpExchange(it))
            }
        } catch (e: Exception) {
            // Players drop connections whenever they seek or have buffered enough.
            Log.d(TAG, "Connection ended: ${e.message}")
        } finally {
            if (activeRequests.decrementAndGet() == 0) mainHandler.post { restartIdleTimer() }
        }
    }

    private fun respond(http: HttpExchange) {
        val parts = http.path.removePrefix("/album/").split("/")
        val item = parts.getOrNull(2)?.toIntOrNull()?.let { AlbumSession.items.getOrNull(it) }
        if (parts[0] != token || item == null) {
            http.respondNotFound()
            return
        }
        if (!item.isVideo && item.type != "image/gif") {
            val photo = photos.get(http.path)
                ?: MediaImages.forTv(this, item.uri).also { photos.put(http.path, it) }
            http.respondBytes("image/jpeg", photo)
            return
        }
        val descriptor = contentResolver.openFileDescriptor(item.uri, "r")
        if (descriptor == null) {
            http.respondNotFound()
            return
        }
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            http.respondMedia(input.channel, input.channel.size(), item.type)
        }
    }

    private fun restartIdleTimer() {
        mainHandler.removeCallbacks(stopWhenIdle)
        if (activeRequests.get() == 0) mainHandler.postDelayed(stopWhenIdle, IDLE_LIMIT_MS)
    }

    @Suppress("DEPRECATION")
    private fun keepAwake() {
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WebCastTV:album")
                .apply { acquire(12 * 60 * 60_000L) }
        }
        if (wifiLock == null) {
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "WebCastTV:album")
                .apply { acquire() }
        }
    }

    private fun newToken(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.album), NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val immutable = PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, AlbumActivity::class.java), immutable)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, MediaServerService::class.java).setAction(ACTION_STOP), immutable
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_img)
            .setContentTitle(getString(R.string.album_notification))
            .setContentText(getString(R.string.album_notification_text))
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop_casting), stop)
            .setOngoing(true)
            .build()
    }
}
