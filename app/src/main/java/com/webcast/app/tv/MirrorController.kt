package com.webcast.app.tv

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

/**
 * Asks for screen capture permission once, then streams while a phone is watching and the TV page
 * is in the foreground. Must be created in onCreate and used on the main thread.
 */
class MirrorController(
    private val activity: AppCompatActivity,
    private val output: ScreenStreamer.Output
) {
    private val manager =
        activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    private var streamer: ScreenStreamer? = null
    private var watching = false
    private var fast = false
    private var inForeground = false
    private var asking = false

    private val permissionLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ProjectionService.start(activity) { onPermissionGranted(result.resultCode, data) }
            } else {
                asking = false
                sendStatus("denied")
            }
        }

    val screenSize: Point
        get() = Point().also {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay.getRealSize(it)
        }

    fun onWatchersChanged(hasWatchers: Boolean, preferFast: Boolean) {
        watching = hasWatchers
        fast = preferFast
        val current = streamer
        when {
            !hasWatchers -> current?.pause()
            current != null -> if (inForeground) current.start(fast)
            else -> askPermission()
        }
    }

    fun onFrameAcknowledged() {
        streamer?.onFrameAcknowledged()
    }

    fun onStart() {
        inForeground = true
        if (watching) streamer?.start(fast)
    }

    /** Stops streaming so that other apps on the TV are never sent to the phone. */
    fun onStop() {
        inForeground = false
        streamer?.pause()
    }

    fun release() {
        watching = false
        streamer?.release()
        streamer = null
        ProjectionService.stop(activity)
    }

    private fun askPermission() {
        sendStatus("need_permission")
        if (asking) return
        asking = true
        val intent: Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        try {
            permissionLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            asking = false
            sendStatus("unsupported")
        }
    }

    private fun onPermissionGranted(resultCode: Int, data: Intent) {
        asking = false
        if (activity.isDestroyed) {
            ProjectionService.stop(activity)
            return
        }
        try {
            val projection = manager.getMediaProjection(resultCode, data) ?: error("No projection")
            val size = screenSize
            streamer = ScreenStreamer(
                projection, size.x, size.y, activity.resources.displayMetrics.densityDpi, output
            ) { activity.runOnUiThread { onProjectionStopped() } }
            if (watching && inForeground) streamer?.start(fast)
        } catch (e: Exception) {
            Log.e("MirrorController", "Cannot start screen capture", e)
            ProjectionService.stop(activity)
            sendStatus("error")
        }
    }

    private fun onProjectionStopped() {
        streamer?.release()
        streamer = null
        ProjectionService.stop(activity)
        sendStatus("stopped")
    }

    private fun sendStatus(status: String) {
        output.sendMessage(JSONObject().put("type", "mirror_status").put("status", status))
    }
}
