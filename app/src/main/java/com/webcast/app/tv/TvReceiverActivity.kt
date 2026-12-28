package com.webcast.app.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.webcast.app.R
import com.webcast.app.core.AppConfig
import com.webcast.app.core.NetworkUtils
import com.webcast.app.databinding.ActivityTvReceiverBinding
import com.webcast.app.discovery.LanDiscoveryResponder
import com.webcast.app.phone.PhoneRemoteActivity
import org.json.JSONObject

class TvReceiverActivity : AppCompatActivity() {

    companion object {
        private const val KEY_SAVED_URL = "saved_tv_url"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    private lateinit var binding: ActivityTvReceiverBinding
    private lateinit var inputBridge: WebViewInputBridge
    private lateinit var touchInjector: TouchInjector
    private lateinit var mirrorController: MirrorController
    private lateinit var apkInstaller: ApkInstaller
    private lateinit var server: RemoteControlServer
    private lateinit var discoveryResponder: LanDiscoveryResponder

    private var isDesktopMode = true
    private var zoomPercent = 100
    private var currentUrl = ""
    private var currentTitle = ""
    private var connectedClients = 0
    private var lastBackPressMs = 0L
    private var isTouchDevice = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        isTouchDevice = AppConfig.hasTouchscreen(this) && !AppConfig.isAndroidTvDevice(this)

        binding = ActivityTvReceiverBinding.inflate(layoutInflater)
        setContentView(binding.root)

        enterImmersiveMode()
        setupWebView()
        setupPairingOverlay()
        setupBackNavigation()

        inputBridge = WebViewInputBridge(binding.webView, binding.cursorOverlay)
        touchInjector = TouchInjector(binding.webView) { mirrorController.screenSize }

        apkInstaller = ApkInstaller(this) { message ->
            server.broadcastState(JSONObject().put("type", "install_status").put("message", message))
        }

        server = RemoteControlServer(
            context = this,
            apkInstaller = apkInstaller,
            onCommand = { client, cmd -> runOnUiThread { handleRemoteCommand(client, cmd) } },
            onClientCountChanged = { count ->
                runOnUiThread {
                    connectedClients = count
                    updateConnectionBadge()
                }
            },
            onClientClosed = { client ->
                runOnUiThread { touchInjector.releaseClient(client) }
            },
            onMirrorRequested = { watching ->
                runOnUiThread { if (!isDestroyed) mirrorController.onWatchersChanged(watching) }
            },
            onFrameAcknowledged = { runOnUiThread { mirrorController.onFrameAcknowledged() } }
        )
        mirrorController = MirrorController(this, server)
        server.start()

        discoveryResponder = LanDiscoveryResponder(this)
        discoveryResponder.start()

        val restoredUrl = savedInstanceState?.getString(KEY_SAVED_URL).orEmpty()
        if (restoredUrl.isNotEmpty()) {
            currentUrl = restoredUrl
            setOverlayVisible(false)
            binding.webView.loadUrl(restoredUrl)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SAVED_URL, currentUrl)
    }

    override fun onStart() {
        super.onStart()
        mirrorController.onStart()
        apkInstaller.onStart()
    }

    override fun onStop() {
        mirrorController.onStop()
        apkInstaller.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        discoveryResponder.stop()
        server.stop()
        mirrorController.release()
        apkInstaller.release()
        binding.webView.destroy()
        super.onDestroy()
    }

    private fun switchBackToPhoneMode() {
        AppConfig.setModeOverride(this, AppConfig.AppMode.PHONE)
        val intent = Intent(this, PhoneRemoteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(intent)
        finish()
    }

    private fun setOverlayVisible(visible: Boolean) {
        binding.pairingOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        binding.btnCloseOverlay.visibility =
            if (visible && currentUrl.isNotEmpty()) View.VISIBLE else View.GONE
        // On a touchscreen phone/tablet, keep a floating quick-return button when overlay is hidden;
        // on a real Sony TV, keep 100% pure immersive zero-chrome view.
        binding.btnFloatingTouchMenu.visibility =
            if (!visible && isTouchDevice) View.VISIBLE else View.GONE
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.pairingOverlay.visibility == View.VISIBLE && currentUrl.isNotEmpty()) {
                    setOverlayVisible(false)
                    return
                }
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                    return
                }
                if (binding.pairingOverlay.visibility != View.VISIBLE) {
                    setOverlayVisible(true)
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    return
                }
                lastBackPressMs = now
                val tip = if (isTouchDevice) {
                    "再按一次退出，或点击右上角「切回手机遥控端」"
                } else {
                    "再按一次返回键退出应用"
                }
                Toast.makeText(this@TvReceiverActivity, tip, Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = DESKTOP_UA
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                binding.progressBar.visibility = View.VISIBLE
                currentUrl = url.orEmpty()
                pushStateToClients()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                binding.progressBar.visibility = View.GONE
                currentUrl = url.orEmpty()
                currentTitle = view.title.orEmpty()
                pushStateToClients()
            }
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.progress = newProgress
            }
            override fun onReceivedTitle(view: WebView?, title: String?) {
                currentTitle = title.orEmpty()
                pushStateToClients()
            }
        }
    }

    private fun setupPairingOverlay() {
        val ip = NetworkUtils.getLocalIpv4Address()
        val webRemoteUrl = "http://$ip:${AppConfig.HTTP_PORT}"
        binding.tvAddressText.text = webRemoteUrl
        binding.tvWsAddressText.text = "本机地址 $ip · 局域网自动发现已就绪"
        binding.qrImageView.setImageBitmap(QrCodeGenerator.generate(webRemoteUrl, 400))

        binding.btnSwitchToPhone.setOnClickListener { switchBackToPhoneMode() }
        binding.btnFloatingTouchMenu.setOnClickListener { switchBackToPhoneMode() }
        binding.btnCloseOverlay.setOnClickListener { setOverlayVisible(false) }

        updateConnectionBadge()
    }

    private fun updateConnectionBadge() {
        if (connectedClients > 0) {
            binding.tvStatusDot.setBackgroundResource(R.drawable.dot_status_online)
            binding.tvStatusBadge.text = "已连接 $connectedClients 台手机遥控器"
            binding.tvStatusBadge.setTextColor(0xFF10B981.toInt())
        } else {
            binding.tvStatusDot.setBackgroundResource(R.drawable.dot_status_searching)
            binding.tvStatusBadge.text = "等待手机自动发现连接..."
            binding.tvStatusBadge.setTextColor(0xFFF59E0B.toInt())
        }
    }

    private fun handleTouch(client: Any, cmd: JSONObject) {
        if (binding.pairingOverlay.visibility == View.VISIBLE) {
            if (currentUrl.isNotEmpty() && cmd.optString("action") == "down") setOverlayVisible(false)
            return
        }
        binding.cursorOverlay.hide()
        touchInjector.handle(client, cmd)
    }

    private fun handleRemoteCommand(client: Any, cmd: JSONObject) {
        if (isDestroyed) return
        when (cmd.optString("type")) {
            "touch" -> handleTouch(client, cmd)
            "open_url" -> {
                val rawUrl = cmd.optString("url").trim()
                if (rawUrl.isNotEmpty()) {
                    currentUrl = normalizeUrl(rawUrl)
                    setOverlayVisible(false)
                    binding.webView.loadUrl(currentUrl)
                }
            }
            "cursor_move" -> inputBridge.moveCursor(
                cmd.optDouble("dx", 0.0).toFloat(),
                cmd.optDouble("dy", 0.0).toFloat()
            )
            "cursor_click" -> inputBridge.clickAtCursor()
            "cursor_right_click" -> inputBridge.rightClickAtCursor()
            "drag_start" -> inputBridge.startDrag()
            "drag_end" -> inputBridge.endDrag()
            "scroll" -> inputBridge.scroll(
                cmd.optDouble("dx", 0.0).toFloat(),
                cmd.optDouble("dy", 0.0).toFloat()
            )
            "input_text" -> {
                val text = cmd.optString("text", "")
                if (text.isNotEmpty()) inputBridge.injectText(text, cmd.optBoolean("submit", false))
            }
            "key" -> {
                val keyName = cmd.optString("key", "")
                if (keyName.isNotEmpty()) inputBridge.sendKey(keyName)
            }
            "nav" -> handleNavCommand(cmd.optString("action"))
            "request_state" -> pushStateToClients()
        }
    }

    private fun handleNavCommand(action: String) {
        when (action) {
            "back" -> if (binding.webView.canGoBack()) binding.webView.goBack()
            "forward" -> if (binding.webView.canGoForward()) binding.webView.goForward()
            "reload" -> binding.webView.reload()
            "zoom_in" -> {
                zoomPercent = (zoomPercent + 15).coerceAtMost(250)
                binding.webView.settings.textZoom = zoomPercent
            }
            "zoom_out" -> {
                zoomPercent = (zoomPercent - 15).coerceAtLeast(50)
                binding.webView.settings.textZoom = zoomPercent
            }
            "toggle_ua" -> {
                isDesktopMode = !isDesktopMode
                binding.webView.settings.userAgentString = if (isDesktopMode) DESKTOP_UA else null
                if (currentUrl.isNotEmpty()) binding.webView.reload()
                Toast.makeText(
                    this,
                    if (isDesktopMode) "已切换为桌面版网页" else "已切换为移动版网页",
                    Toast.LENGTH_SHORT
                ).show()
            }
            "toggle_cursor" -> binding.cursorOverlay.toggleVisibility()
            "toggle_pairing" -> {
                setOverlayVisible(binding.pairingOverlay.visibility != View.VISIBLE)
            }
            "fullscreen" -> enterImmersiveMode()
        }
        pushStateToClients()
    }

    private fun pushStateToClients() {
        val state = JSONObject().apply {
            put("type", "state")
            put("url", currentUrl)
            put("title", currentTitle)
            put("canGoBack", binding.webView.canGoBack())
            put("canGoForward", binding.webView.canGoForward())
            put("desktopMode", isDesktopMode)
            put("zoom", zoomPercent)
        }
        server.broadcastState(state)
    }

    private fun normalizeUrl(input: String): String = when {
        input.startsWith("http://", ignoreCase = true) -> input
        input.startsWith("https://", ignoreCase = true) -> input
        else -> "https://$input"
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO) {
            handleNavCommand("toggle_pairing")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
