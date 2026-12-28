package com.webcast.app.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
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
 * Lets the TV play one video that stays on this phone. Only that video is reachable, under a random
 * address. Runs in the foreground so that playback continues while the phone is locked.
 */
class StreamService : Service() {

    companion object {
        private const val TAG = "StreamService"
        private const val CHANNEL_ID = "phone_video"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_STOP = "com.webcast.app.STOP_STREAM"
        private const val READ_TIMEOUT_MS = 30_000
        /** How long a paused video stays available. */
        private const val IDLE_LIMIT_MS = 30 * 60_000L

        fun play(context: Context, uri: Uri) {
            val intent = Intent(context, StreamService::class.java)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private class Video(val uri: Uri, val name: String, val size: Long, val type: String, val token: String)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool()
    private val activeRequests = AtomicInteger(0)
    private val stopWhenIdle = Runnable { stopSelf() }
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var server: ServerSocket? = null
    @Volatile
    private var video: Video? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uri = intent?.data
        val info = uri?.let { FileInfo.read(this, it) }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        // Android requires this call after every foreground start, even when stopping right away.
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(info?.name.orEmpty()), type)
        if (intent?.action == ACTION_STOP || uri == null || info == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val socket = server ?: startServer()
            val next = Video(uri, info.name, info.size, FileInfo.typeOf(this, uri, info.name), newToken())
            video = next
            keepAwake()
            restartIdleTimer()
            RemoteSessionManager.wsClient.playStream(next.name, socket.localPort, next.token)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start streaming", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stopWhenIdle)
        video = null
        try { server?.close() } catch (_: Exception) {}
        server = null
        executor.shutdownNow()
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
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
                val http = HttpExchange(it)
                val current = video
                if (current == null || http.path != "/stream/${current.token}") {
                    http.respondNotFound()
                    return
                }
                val descriptor = contentResolver.openFileDescriptor(current.uri, "r")
                if (descriptor == null) {
                    http.respondNotFound()
                    return
                }
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                    val size = if (current.size > 0) current.size else input.channel.size()
                    http.respondMedia(input.channel, size, current.type)
                }
            }
        } catch (e: Exception) {
            // Players drop connections whenever they seek or have buffered enough.
            Log.d(TAG, "Connection ended: ${e.message}")
        } finally {
            if (activeRequests.decrementAndGet() == 0) mainHandler.post { restartIdleTimer() }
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
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WebCastTV:stream")
                .apply { acquire(12 * 60 * 60_000L) }
        }
        if (wifiLock == null) {
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "WebCastTV:stream")
                .apply { acquire() }
        }
    }

    private fun newToken(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun notification(name: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "播放手机里的视频", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val immutable = PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, PhoneRemoteActivity::class.java), immutable)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, StreamService::class.java).setAction(ACTION_STOP), immutable
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_video)
            .setContentTitle("正在电视上播放")
            .setContentText(name)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .setOngoing(true)
            .build()
    }
}
