package com.webcast.app.tv

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.Log
import android.view.Surface
import org.json.JSONObject
import java.nio.ByteBuffer

/**
 * Streams the screen as H.264. The projection and its virtual display live until [release];
 * the encoder is recreated whenever a phone joins, so every viewer starts from a key frame.
 *
 * Each frame is one flag byte (1 = key frame, 0 = delta) followed by Annex B data.
 */
class ScreenStreamer(
    private val projection: MediaProjection,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val densityDpi: Int,
    private val output: Output,
    private val onProjectionStopped: () -> Unit
) {
    interface Output {
        /** Largest number of frames any phone has not acknowledged yet. */
        fun pendingFrames(): Int
        fun networkMs(): Int
        fun sendMessage(message: JSONObject)
        fun sendFrame(frame: ByteArray)
    }

    companion object {
        private const val TAG = "ScreenStreamer"
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val MAX_FRAME_RATE = 30
        private const val MIN_FRAME_RATE = 20
        private const val REPEAT_AFTER_US = 100_000L
        private const val MAX_PENDING_FRAMES = 12
        private const val RESUME_PENDING_FRAMES = 2
        private const val STATS_INTERVAL_MS = 2000L
        private const val SLOW_ENCODE_MS = 200L
        private const val SLOW_ROUNDS_BEFORE_DOWNGRADE = 3
        private const val MIN_FRAMES_TO_JUDGE = 15
        private const val FAST_PRESET = 2
        private val PRESETS = listOf(1920 to 8_000_000, 1280 to 5_000_000, 960 to 3_500_000)
    }

    private val thread = HandlerThread("ScreenStreamer").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var released = false

    private var congested = false
    private var waitingForKey = false
    private var presetIndex = 0
    private var bestPreset = 0
    private var pictureHeight = 0
    private var slowRounds = 0
    private var frameCount = 0
    private var encodeMsTotal = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            onProjectionStopped()
        }
    }

    private val statsRunnable = object : Runnable {
        override fun run() {
            if (codec == null) return
            val fps = frameCount * 1000 / STATS_INTERVAL_MS
            val encodeMs = if (frameCount > 0) encodeMsTotal / frameCount else 0L
            val stats = JSONObject()
                .put("type", "mirror_stats")
                .put("height", pictureHeight)
                .put("fps", fps)
                .put("encodeMs", encodeMs)
                .put("networkMs", output.networkMs())
            Log.i(TAG, stats.toString())
            output.sendMessage(stats)
            val slow = frameCount >= MIN_FRAMES_TO_JUDGE && encodeMs > SLOW_ENCODE_MS
            slowRounds = if (slow) slowRounds + 1 else 0
            frameCount = 0
            encodeMsTotal = 0
            if (slowRounds >= SLOW_ROUNDS_BEFORE_DOWNGRADE && presetIndex < PRESETS.lastIndex) {
                bestPreset = ++presetIndex
                restartEncoder()
            } else {
                handler.postDelayed(this, STATS_INTERVAL_MS)
            }
        }
    }

    init {
        projection.registerCallback(projectionCallback, handler)
    }

    /** Starts streaming, or restarts it so that a newly joined phone gets a complete picture. */
    fun start(fast: Boolean) {
        handler.post {
            if (released) return@post
            presetIndex = if (fast) FAST_PRESET else bestPreset
            restartEncoder()
        }
    }

    /** Uses the best preset the encoder accepts; presets that failed or were too slow are not retried. */
    private fun restartEncoder() {
        stopEncoder()
        while (true) {
            val (maxSide, bitrate) = PRESETS[presetIndex]
            if (tryStart(maxSide, bitrate)) return
            if (presetIndex == PRESETS.lastIndex) break
            bestPreset = ++presetIndex
        }
        output.sendMessage(JSONObject().put("type", "mirror_status").put("status", "error"))
    }

    fun pause() {
        handler.post { stopEncoder() }
    }

    fun release() {
        handler.post {
            if (released) return@post
            released = true
            stopEncoder()
            display?.release()
            display = null
            projection.unregisterCallback(projectionCallback)
            projection.stop()
            thread.quitSafely()
        }
    }

    fun onFrameAcknowledged() {
        handler.post { recoverIfDrained() }
    }

    private fun tryStart(maxSide: Int, bitrate: Int): Boolean {
        var encoder: MediaCodec? = null
        try {
            encoder = MediaCodec.createEncoderByType(MIME)
            val caps = encoder.codecInfo.getCapabilitiesForType(MIME).videoCapabilities
            val scale = minOf(1f, maxSide.toFloat() / maxOf(screenWidth, screenHeight))
            val width = align(screenWidth * scale, caps.widthAlignment)
            val height = align(screenHeight * scale, caps.heightAlignment)
            // Some encoders reach 1080p at slightly less than 30 fps, so follow what they report.
            val rate = caps.getSupportedFrameRatesFor(width, height).upper.toInt().coerceAtMost(MAX_FRAME_RATE)
            check(rate >= MIN_FRAME_RATE) { "Encoder only reaches $rate fps at ${width}x$height" }
            encoder.setCallback(EncoderCallback(width, height), handler)
            encoder.configure(encoderFormat(width, height, rate, bitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            codec = encoder
            inputSurface = surface
            encoder.start()
            attachDisplay(width, height, surface)
            pictureHeight = height
            congested = false
            waitingForKey = true
            slowRounds = 0
            frameCount = 0
            encodeMsTotal = 0
            handler.postDelayed(statsRunnable, STATS_INTERVAL_MS)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot stream at max side $maxSide", e)
            if (codec == null) encoder?.release()
            stopEncoder()
            return false
        }
    }

    private fun align(value: Float, alignment: Int): Int {
        val step = maxOf(2, alignment)
        return (value.toInt() / step * step).coerceAtLeast(step)
    }

    private fun encoderFormat(width: Int, height: Int, rate: Int, bitrate: Int) =
        MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, rate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, rate.toFloat())
            // Repeats sharpen the last picture after motion stops and flush encoders that hold a frame.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_AFTER_US)
        }

    private fun attachDisplay(width: Int, height: Int, surface: Surface) {
        val current = display
        if (current == null) {
            display = projection.createVirtualDisplay(
                "WebCastMirror", width, height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler
            )
        } else {
            current.resize(width, height, densityDpi)
            current.surface = surface
        }
    }

    private fun stopEncoder() {
        handler.removeCallbacks(statsRunnable)
        display?.surface = null
        codec?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        codec = null
        inputSurface?.release()
        inputSurface = null
    }

    private fun recoverIfDrained() {
        val encoder = codec ?: return
        if (!congested || output.pendingFrames() > RESUME_PENDING_FRAMES) return
        congested = false
        waitingForKey = true
        encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        // A static screen produces no new frame, so reattach the surface to force one.
        display?.surface = null
        display?.surface = inputSurface
    }

    private fun deliver(data: ByteBuffer, info: MediaCodec.BufferInfo) {
        val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        if (!congested && output.pendingFrames() >= MAX_PENDING_FRAMES) congested = true
        if (congested || (waitingForKey && !isKey)) return
        waitingForKey = false

        val frame = ByteArray(info.size + 1)
        frame[0] = if (isKey) 1 else 0
        data.position(info.offset)
        data.limit(info.offset + info.size)
        data.get(frame, 1, info.size)
        output.sendFrame(frame)

        frameCount++
        encodeMsTotal += ((System.nanoTime() / 1000 - info.presentationTimeUs) / 1000).coerceIn(0, 1000)
    }

    private inner class EncoderCallback(
        private val width: Int,
        private val height: Int
    ) : MediaCodec.Callback() {

        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            if (codec !== this@ScreenStreamer.codec) return
            output.sendMessage(
                JSONObject()
                    .put("type", "mirror_config")
                    .put("width", width)
                    .put("height", height)
                    .put("csd0", encode(format.getByteBuffer("csd-0")))
                    .put("csd1", encode(format.getByteBuffer("csd-1")))
            )
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (codec !== this@ScreenStreamer.codec) return
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (!isConfig && info.size > 0) codec.getOutputBuffer(index)?.let { deliver(it, info) }
            codec.releaseOutputBuffer(index, false)
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            if (codec !== this@ScreenStreamer.codec) return
            Log.e(TAG, "Encoder failed", e)
            stopEncoder()
            output.sendMessage(JSONObject().put("type", "mirror_status").put("status", "error"))
        }

        private fun encode(buffer: ByteBuffer?): String {
            val copy = buffer?.duplicate() ?: return ""
            val bytes = ByteArray(copy.remaining())
            copy.get(bytes)
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    }
}
