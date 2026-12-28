package com.webcast.app.phone

import android.os.Bundle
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
class MirrorActivity : AppCompatActivity(), RemoteSessionManager.UiObserver {

    companion object {
        private const val FIRST_FRAME_TIMEOUT_MS = 4000L
    }

    private lateinit var binding: ActivityMirrorBinding
    private val wsClient get() = RemoteSessionManager.wsClient
    private val noFrameHint = Runnable {
        binding.tvMirrorStatus.text = "没有收到电视画面\n请确认电视端也已更新到新版，且系统为 Android 8.0 或以上"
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
        RemoteSessionManager.frameListener = { bitmap ->
            binding.root.removeCallbacks(noFrameHint)
            binding.tvMirrorStatus.visibility = View.GONE
            binding.mirrorView.setFrame(bitmap)
        }
        RemoteSessionManager.attachObserver(this)
    }

    override fun onStop() {
        binding.root.removeCallbacks(noFrameHint)
        wsClient.setMirrorEnabled(false)
        RemoteSessionManager.frameListener = null
        RemoteSessionManager.detachObserver(this)
        super.onStop()
    }

    override fun onConnectionChanged(connected: Boolean, label: String) {
        binding.root.removeCallbacks(noFrameHint)
        binding.mirrorView.setFrame(null)
        binding.tvMirrorStatus.visibility = View.VISIBLE
        if (connected) {
            binding.tvMirrorStatus.text = "正在获取电视画面..."
            binding.root.postDelayed(noFrameHint, FIRST_FRAME_TIMEOUT_MS)
            wsClient.setMirrorEnabled(true)
        } else {
            binding.tvMirrorStatus.text = label
        }
    }

    override fun onTvStateUpdated(state: JSONObject) = Unit

    override fun onDevicesUpdated(devices: List<DiscoveredTv>) = Unit
}
