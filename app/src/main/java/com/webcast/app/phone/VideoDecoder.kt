package com.webcast.app.phone

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.Log
import android.view.Surface
import org.json.JSONObject
import java.nio.ByteBuffer

/** Decodes the TV's H.264 stream onto [surface], showing every frame as soon as it is ready. */
class VideoDecoder(
    private val surface: Surface,
    private val onFirstFrame: () -> Unit,
    private val onError: () -> Unit
) {
    companion object {
        private const val TAG = "VideoDecoder"
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    }

    private val thread = HandlerThread("VideoDecoder").apply { start() }
    private val handler = Handler(thread.looper)
    private val freeInputs = ArrayDeque<Int>()
    private val pendingFrames = ArrayDeque<ByteArray>()
    private var codec: MediaCodec? = null
    private var waitingForKey = true
    private var shownFirstFrame = false
    private var frameIndex = 0L

    fun configure(config: JSONObject) {
        handler.post {
            stopCodec()
            try {
                startCodec(config)
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun submit(frame: ByteArray) {
        handler.post {
            if (codec == null || frame.size < 2) return@post
            if (waitingForKey && frame[0].toInt() != 1) return@post
            waitingForKey = false
            pendingFrames.addLast(frame)
            feed()
        }
    }

    /** Blocks until the decoder no longer uses the surface. */
    fun release() {
        handler.post {
            stopCodec()
            thread.quitSafely()
        }
        thread.join(1000)
    }

    private fun startCodec(config: JSONObject) {
        val format = MediaFormat.createVideoFormat(MIME, config.getInt("width"), config.getInt("height"))
        format.setByteBuffer("csd-0", ByteBuffer.wrap(Base64.decode(config.getString("csd0"), Base64.NO_WRAP)))
        val csd1 = Base64.decode(config.getString("csd1"), Base64.NO_WRAP)
        if (csd1.isNotEmpty()) format.setByteBuffer("csd-1", ByteBuffer.wrap(csd1))
        format.setInteger(MediaFormat.KEY_PRIORITY, 0)

        val decoder = MediaCodec.createDecoderByType(MIME)
        codec = decoder
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val caps = decoder.codecInfo.getCapabilitiesForType(MIME)
            if (caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
        }
        decoder.setCallback(DecoderCallback(), handler)
        decoder.configure(format, surface, null, 0)
        decoder.start()
    }

    private fun stopCodec() {
        codec?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        codec = null
        freeInputs.clear()
        pendingFrames.clear()
        waitingForKey = true
        shownFirstFrame = false
        frameIndex = 0
    }

    private fun feed() {
        val decoder = codec ?: return
        try {
            while (freeInputs.isNotEmpty() && pendingFrames.isNotEmpty()) {
                val index = freeInputs.removeFirst()
                val frame = pendingFrames.removeFirst()
                val buffer = decoder.getInputBuffer(index) ?: continue
                buffer.clear()
                buffer.put(frame, 1, frame.size - 1)
                decoder.queueInputBuffer(index, 0, frame.size - 1, frameIndex++ * 33_333L, 0)
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    private fun fail(e: Exception) {
        Log.e(TAG, "Decoder failed", e)
        stopCodec()
        onError()
    }

    private inner class DecoderCallback : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            if (codec !== this@VideoDecoder.codec) return
            freeInputs.addLast(index)
            feed()
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (codec !== this@VideoDecoder.codec) return
            codec.releaseOutputBuffer(index, info.size > 0)
            if (!shownFirstFrame) {
                shownFirstFrame = true
                onFirstFrame()
            }
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            if (codec === this@VideoDecoder.codec) fail(e)
        }
    }
}
