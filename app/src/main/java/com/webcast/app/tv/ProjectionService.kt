package com.webcast.app.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.webcast.app.R

/** Foreground service that Android requires while the screen is being captured. */
class ProjectionService : Service() {

    companion object {
        private const val CHANNEL_ID = "screen_mirror"
        private const val NOTIFICATION_ID = 1
        private var onReady: (() -> Unit)? = null

        /** Calls [ready] on the main thread once the service is in the foreground. */
        fun start(context: Context, ready: () -> Unit) {
            onReady = ready
            ContextCompat.startForegroundService(context, Intent(context, ProjectionService::class.java))
        }

        fun stop(context: Context) {
            onReady = null
            context.stopService(Intent(context, ProjectionService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        val ready = onReady
        onReady = null
        if (ready != null) ready() else stopSelf()
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.mirror_channel), NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.mirror_notification))
            .setOngoing(true)
            .build()
    }
}
