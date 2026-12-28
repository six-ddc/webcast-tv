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
        binding.tvMirrorStatus.text = "没有收到电视画面\n请确认手机和电视安装的是同一个新版本"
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
        binding.btnMirrorQualityLabel.text = if (prefersFast) "流畅" else "清晰"
        binding.btnMirrorQuality.contentDescription =
            if (prefersFast) "现在是流畅，点按换成清晰" else "现在是清晰，点按换成流畅"
    }

    private fun showZoomButton() {
        val adjusting = binding.mirrorView.isAdjusting
        binding.btnMirrorZoomLabel.text = if (adjusting) "完成" else "放大"
        binding.btnMirrorZoomIcon.setImageResource(if (adjusting) R.drawable.ic_check else R.drawable.ic_zoom)
        if (adjusting) toast("双指缩放，单指移动，调好后点“完成”")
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

    override fun onConnectionChanged(connected: Boolean, label: String) {
        tvConnected = connected
        stopMirror()
        if (connected) startMirror() else showStatus(label)
    }

    private fun startMirror() {
        if (!surfaceReady || !tvConnected || decoder != null) return
        showStatus("正在获取电视画面...")
        binding.root.postDelayed(noFrameHint, FIRST_FRAME_TIMEOUT_MS)
        decoder = VideoDecoder(
            surface = binding.mirrorView.surfaceView.holder.surface,
            onFirstFrame = { runOnUiThread { showPicture() } },
            onError = { runOnUiThread { showStatus("手机解码画面失败，请退出后重试") } }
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

    private fun showStatus(text: String) {
        binding.root.removeCallbacks(noFrameHint)
        binding.mirrorView.acceptsTouch = false
        binding.tvMirrorStats.text = ""
        binding.tvMirrorStatus.text = text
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
                binding.tvMirrorStats.text =
                    "${message.optInt("height")}p\n${message.optInt("fps")} 帧\n编码 ${message.optInt("encodeMs")}\n网络 ${message.optInt("networkMs")}"
            }
        }
    }

    private fun statusText(status: String) = when (status) {
        "need_permission" -> "请用电视遥控器允许录制屏幕\n允许后画面会自动出现"
        "denied" -> "电视上没有允许录制屏幕\n退出后重新进入可再次申请"
        "unsupported" -> "这台电视不支持录制屏幕，请使用触控板操作"
        "stopped" -> "电视已停止录制屏幕\n退出后重新进入可再次申请"
        else -> "电视画面编码失败，请退出后重试"
    }
}
