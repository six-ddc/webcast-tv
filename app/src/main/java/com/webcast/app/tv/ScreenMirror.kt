package com.webcast.app.tv

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream

/**
 * Captures [view] as downscaled JPEG frames for the phone. Runs only while a phone is watching,
 * slows down when the picture is static or a finger is pressed, and skips identical frames.
 * All public methods must be called on the main thread.
 */
class ScreenMirror(
    private val window: Window,
    private val view: View,
    private val canSend: () -> Boolean,
    private val onFrame: (ByteArray) -> Unit
) {
    companion object {
        private const val MAX_SIDE = 960
        private const val JPEG_QUALITY = 70
        private const val ACTIVE_INTERVAL_MS = 120L
        private const val PRESSED_INTERVAL_MS = 300L
        private const val CHANGING_INTERVAL_MS = 400L
        private const val IDLE_INTERVAL_MS = 1000L
        private const val ACTIVE_WINDOW_MS = 2500L

        val isSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureRunnable = Runnable { capture() }
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var bitmap: Bitmap? = null
    private var lastFrame: ByteArray? = null
    private var capturing = false
    private var pressed = false
    private var changing = false
    private var activeUntil = 0L
    private var nextCaptureAt = 0L

    private val running get() = worker != null

    /** Starts capturing, or resends the current picture if already running. */
    fun start() {
        if (!isSupported) return
        lastFrame = null
        if (!running) {
            val thread = HandlerThread("ScreenMirror").apply { start() }
            worker = thread
            workerHandler = Handler(thread.looper)
        }
        poke()
    }

    fun stop() {
        mainHandler.removeCallbacks(captureRunnable)
        worker?.quitSafely()
        worker = null
        workerHandler = null
        bitmap = null
        lastFrame = null
        capturing = false
        pressed = false
        changing = false
    }

    /** Leaves more GPU time to the page while a finger is down. */
    fun setPressed(value: Boolean) {
        pressed = value
        poke()
    }

    /** Signals that the page is likely to change soon. */
    fun poke() {
        activeUntil = SystemClock.uptimeMillis() + ACTIVE_WINDOW_MS
        if (running && !capturing) scheduleNext()
    }

    private fun interval(): Long = when {
        pressed -> PRESSED_INTERVAL_MS
        SystemClock.uptimeMillis() < activeUntil -> ACTIVE_INTERVAL_MS
        changing -> CHANGING_INTERVAL_MS
        else -> IDLE_INTERVAL_MS
    }

    private fun scheduleNext() {
        val now = SystemClock.uptimeMillis()
        val target = now + interval()
        if (nextCaptureAt in now..target) return
        nextCaptureAt = target
        mainHandler.removeCallbacks(captureRunnable)
        mainHandler.postAtTime(captureRunnable, target)
    }

    private fun finishCapture() {
        capturing = false
        nextCaptureAt = 0L
        scheduleNext()
    }

    private fun capture() {
        val handler = workerHandler ?: return
        if (!isSupported || !canSend() || view.width <= 0 || view.height <= 0) {
            finishCapture()
            return
        }
        capturing = true
        requestCopy(handler)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun requestCopy(handler: Handler) {
        val session = worker
        val target = obtainBitmap()
        val origin = IntArray(2).also { view.getLocationInWindow(it) }
        val src = Rect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height)
        try {
            PixelCopy.request(window, src, target, { result ->
                val jpeg = if (result == PixelCopy.SUCCESS) encode(target) else null
                mainHandler.post { if (worker === session) deliver(jpeg) }
            }, handler)
        } catch (_: IllegalArgumentException) {
            // The window has no surface while the activity is in the background.
            finishCapture()
        }
    }

    private fun deliver(jpeg: ByteArray?) {
        if (jpeg != null) {
            changing = !jpeg.contentEquals(lastFrame)
            if (changing) {
                lastFrame = jpeg
                onFrame(jpeg)
            }
        }
        finishCapture()
    }

    private fun obtainBitmap(): Bitmap {
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(view.width, view.height))
        val w = (view.width * scale).toInt().coerceAtLeast(1)
        val h = (view.height * scale).toInt().coerceAtLeast(1)
        bitmap?.let { if (it.width == w && it.height == h) return it }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap = it }
    }

    private fun encode(source: Bitmap): ByteArray {
        val out = ByteArrayOutputStream(96 * 1024)
        source.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        return out.toByteArray()
    }
}
