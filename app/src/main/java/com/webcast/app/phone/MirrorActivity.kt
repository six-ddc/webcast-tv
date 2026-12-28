package com.webcast.app.phone

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.webcast.app.R
import com.webcast.app.databinding.ActivityMirrorBinding
import org.json.JSONObject

/** Fullscreen landscape view of the TV page that can be touched directly. */
class MirrorActivity : RemoteActivity(), RemoteSessionManager.MirrorListener, SurfaceHolder.Callback {

    companion object {
        private const val FIRST_FRAME_TIMEOUT_MS = 4000L
        private const val KEY_FAST = "fast"
        private const val SNAPSHOT_WIDTH = 720
    }

    private lateinit var binding: ActivityMirrorBinding
    @Volatile
    private var decoder: VideoDecoder? = null
    private var surfaceReady = false
    private var tvConnected = false
    private val noFrameHint = Runnable {
        binding.tvMirrorStatus.setText(R.string.mirror_no_frame)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMirrorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(cutout.left, cutout.top, cutout.right, 0)
            binding.keyboardBar.translationY = -keyboard.bottom.toFloat()
            insets
        }

        binding.mirrorView.surfaceView.holder.addCallback(this)
        binding.mirrorView.onTouch = { wsClient.send(it) }
        binding.btnMirrorExit.setOnClickListener { finish() }
        binding.btnMirrorBack.setOnClickListener { wsClient.sendNav("back") }
        binding.btnMirrorReload.setOnClickListener { wsClient.sendNav("reload") }
        binding.btnMirrorZoom.setOnClickListener {
            binding.mirrorView.isAdjusting = !binding.mirrorView.isAdjusting
            showZoomButton()
        }
        binding.btnMirrorKeyboard.setOnClickListener {
            showKeyboard(binding.keyboardBar.visibility != View.VISIBLE)
        }
        binding.btnMirrorQuality.setOnClickListener { toggleQuality() }
        binding.btnSendText.setOnClickListener { sendText() }
        binding.etRemoteText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendText()
                true
            } else {
                false
            }
        }
        showQualityButton()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onStart() {
        RemoteSessionManager.mirrorListener = this
        super.onStart()
    }

    override fun onStop() {
        stopMirror()
        RemoteSessionManager.mirrorListener = null
        super.onStop()
    }

    override fun onPause() {
        saveSnapshot()
        super.onPause()
    }

    private val preferences get() = getSharedPreferences("mirror", MODE_PRIVATE)

    private val prefersFast: Boolean get() = preferences.getBoolean(KEY_FAST, false)

    private fun toggleQuality() {
        preferences.edit().putBoolean(KEY_FAST, !prefersFast).apply()
        showQualityButton()
        if (decoder != null) wsClient.startMirror(prefersFast)
    }

    private fun showQualityButton() {
        binding.btnMirrorQualityLabel.setText(
            if (prefersFast) R.string.quality_smooth else R.string.quality_sharp
        )
        binding.btnMirrorQuality.contentDescription =
            getString(if (prefersFast) R.string.quality_smooth_description else R.string.quality_sharp_description)
    }

    private fun showZoomButton() {
        val adjusting = binding.mirrorView.isAdjusting
        binding.btnMirrorZoomLabel.setText(if (adjusting) R.string.done else R.string.zoom)
        binding.btnMirrorZoomIcon.setImageResource(if (adjusting) R.drawable.ic_check else R.drawable.ic_zoom)
        if (adjusting) toast(R.string.zoom_help)
    }

    private fun showKeyboard(visible: Boolean) {
        val manager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        binding.keyboardBar.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            binding.etRemoteText.requestFocus()
            manager.showSoftInput(binding.etRemoteText, 0)
        } else {
            manager.hideSoftInputFromWindow(binding.etRemoteText.windowToken, 0)
        }
    }

    private fun sendText() {
        val text = binding.etRemoteText.text.toString()
        if (text.isEmpty()) wsClient.sendKey("Enter") else wsClient.inputText(text, submit = false)
        binding.etRemoteText.setText("")
    }

    /** Keeps the current picture for the home screen. */
    private fun saveSnapshot() {
        val view = binding.mirrorView.surfaceView
        val url = RemoteSessionManager.lastTvState?.let { HistoryStore.urlOf(it) }.orEmpty()
        if (!binding.mirrorView.acceptsTouch || url.isEmpty() || !view.holder.surface.isValid) return
        val picture = Bitmap.createBitmap(
            SNAPSHOT_WIDTH, SNAPSHOT_WIDTH * view.height / view.width.coerceAtLeast(1), Bitmap.Config.ARGB_8888
        )
        try {
            PixelCopy.request(view, picture, { result ->
                if (result == PixelCopy.SUCCESS) LastScreen.put(applicationContext, url, picture)
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            // The surface went away first, so the previous picture stays.
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        startMirror()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        stopMirror()
    }

    override fun onConnectionChanged(connected: Boolean, label: Int) {
        tvConnected = connected
        stopMirror()
        if (connected) startMirror() else showStatus(label)
    }

    private fun startMirror() {
        if (!surfaceReady || !tvConnected || decoder != null) return
        showStatus(R.string.mirror_loading)
        binding.root.postDelayed(noFrameHint, FIRST_FRAME_TIMEOUT_MS)
        decoder = VideoDecoder(
            surface = binding.mirrorView.surfaceView.holder.surface,
            onFirstFrame = { runOnUiThread { showPicture() } },
            onError = { runOnUiThread { showStatus(R.string.mirror_decode_failed) } }
        )
        wsClient.startMirror(prefersFast)
    }

    private fun stopMirror() {
        binding.root.removeCallbacks(noFrameHint)
        binding.mirrorView.acceptsTouch = false
        val current = decoder ?: return
        decoder = null
        wsClient.stopMirror()
        current.release()
    }

    private fun showPicture() {
        if (decoder == null) return
        binding.root.removeCallbacks(noFrameHint)
        binding.tvMirrorStatus.visibility = View.GONE
        binding.mirrorView.acceptsTouch = true
    }

    private fun showStatus(@StringRes text: Int) {
        binding.root.removeCallbacks(noFrameHint)
        binding.mirrorView.acceptsTouch = false
        binding.tvMirrorStats.text = ""
        binding.tvMirrorStatus.setText(text)
        binding.tvMirrorStatus.visibility = View.VISIBLE
    }

    override fun onMirrorFrame(frame: ByteArray) {
        decoder?.submit(frame)
    }

    override fun onMirrorMessage(message: JSONObject) {
        when (message.optString("type")) {
            "mirror_config" -> {
                decoder?.configure(message)
                runOnUiThread {
                    binding.mirrorView.setPictureSize(message.optInt("width"), message.optInt("height"))
                }
            }
            "mirror_status" -> runOnUiThread { showStatus(statusText(message.optString("status"))) }
            "mirror_stats" -> runOnUiThread {
                binding.tvMirrorStats.text = getString(
                    R.string.mirror_stats,
                    message.optInt("height"), message.optInt("fps"),
                    message.optInt("encodeMs"), message.optInt("networkMs")
                )
            }
        }
    }

    private fun statusText(status: String): Int = when (status) {
        "need_permission" -> R.string.mirror_need_permission
        "denied" -> R.string.mirror_denied
        "unsupported" -> R.string.mirror_unsupported
        "stopped" -> R.string.mirror_stopped
        else -> R.string.mirror_error
    }
}
