package com.webcast.app.phone

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.databinding.ActivityMirrorBinding
import org.json.JSONObject

/** Fullscreen landscape view of the TV page that can be touched directly. */
class MirrorActivity : AppCompatActivity(),
    RemoteSessionManager.UiObserver,
    RemoteSessionManager.MirrorListener,
    SurfaceHolder.Callback {

    companion object {
        private const val FIRST_FRAME_TIMEOUT_MS = 4000L
    }

    private lateinit var binding: ActivityMirrorBinding
    private val wsClient get() = RemoteSessionManager.wsClient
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
            v.setPadding(cutout.left, cutout.top, cutout.right, cutout.bottom)
            insets
        }

        binding.mirrorView.surfaceView.holder.addCallback(this)
        binding.mirrorView.onTouch = { wsClient.send(it) }
        binding.btnMirrorExit.setOnClickListener { finish() }
        binding.btnMirrorBack.setOnClickListener { wsClient.sendNav("back") }
        binding.btnMirrorReload.setOnClickListener { wsClient.sendNav("reload") }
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
        super.onStart()
        RemoteSessionManager.mirrorListener = this
        RemoteSessionManager.attachObserver(this)
    }

    override fun onStop() {
        stopMirror()
        RemoteSessionManager.mirrorListener = null
        RemoteSessionManager.detachObserver(this)
        super.onStop()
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
        wsClient.setMirrorEnabled(true)
    }

    private fun stopMirror() {
        binding.root.removeCallbacks(noFrameHint)
        binding.mirrorView.acceptsTouch = false
        val current = decoder ?: return
        decoder = null
        wsClient.setMirrorEnabled(false)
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

    override fun onTvStateUpdated(state: JSONObject) = Unit

    override fun onDevicesUpdated(devices: List<DiscoveredTv>) = Unit
}
