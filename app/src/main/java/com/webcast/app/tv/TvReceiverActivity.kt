package com.webcast.app.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import com.webcast.app.R
import com.webcast.app.core.AppConfig
import com.webcast.app.core.AppMessage
import com.webcast.app.core.NetworkUtils
import com.webcast.app.core.WebAddress
import com.webcast.app.core.padForSystemBars
import com.webcast.app.databinding.ActivityTvReceiverBinding
import com.webcast.app.discovery.LanDiscoveryResponder
import com.webcast.app.phone.PhoneRemoteActivity
import org.java_websocket.WebSocket
import org.json.JSONObject
import java.io.File
import java.io.InputStream

class TvReceiverActivity : AppCompatActivity(), FileRoutes.Actions {

    companion object {
        private const val KEY_SAVED_URL = "saved_tv_url"
        private const val NOTICE_MS = 6000L
        private const val EXIT_WINDOW_MS = 2000L
        private const val BLANK_PAGE = "about:blank"
        /** Uploaded pages get their own origin, so they cannot call this app's file API. */
        private const val LOCAL_PAGE_PREFIX = "https://appassets.androidplatform.net/files/"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    private lateinit var binding: ActivityTvReceiverBinding
    private lateinit var inputBridge: WebViewInputBridge
    private lateinit var touchInjector: TouchInjector
    private lateinit var mirrorController: MirrorController
    private lateinit var fileStore: FileStore
    private lateinit var albumPlayer: AlbumPlayer
    private lateinit var apkInstaller: ApkInstaller
    @Volatile
    private var inForeground = false
    private val viewerPrefix = "http://127.0.0.1:${AppConfig.HTTP_PORT}/view?name="
    private val hideNotice = Runnable { binding.tvNotice.visibility = View.GONE }
    private lateinit var server: RemoteControlServer
    private lateinit var discoveryResponder: LanDiscoveryResponder

    private var isDesktopMode = true
    private var zoomPercent = 100
    private var currentUrl = ""
    private var currentTitle = ""
    private var connectedClients = 0
    private var lastBackPressMs = 0L
    private var leavingPage = false
    private var isTouchDevice = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        isTouchDevice = AppConfig.hasTouchscreen(this) && !AppConfig.isAndroidTvDevice(this)

        binding = ActivityTvReceiverBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.pairingOverlay.padForSystemBars()

        fileStore = FileStore(this)
        albumPlayer = AlbumPlayer(
            webView = binding.webView,
            openPage = { openUrl(it) },
            sendStatus = { server.broadcast(it) }
        )
        enterImmersiveMode()
        setupWebView()
        setupPairingOverlay()
        setupBackNavigation()

        inputBridge = WebViewInputBridge(binding.webView, binding.cursorOverlay)
        touchInjector = TouchInjector(binding.webView) { mirrorController.screenSize }

        apkInstaller = ApkInstaller(
            activity = this,
            store = fileStore,
            onStatus = { message, argument -> sendNotice(message, argument) },
            onFilesChanged = { onFilesChanged() }
        )

        server = RemoteControlServer(
            context = this,
            fileRoutes = FileRoutes(this, fileStore, this),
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
            onMirrorRequested = { watching, fast ->
                runOnUiThread { if (!isDestroyed) mirrorController.onWatchersChanged(watching, fast) }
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
        inForeground = true
    }

    override fun onStop() {
        mirrorController.onStop()
        inForeground = false
        super.onStop()
    }

    override fun onDestroy() {
        discoveryResponder.stop()
        server.stop()
        mirrorController.release()
        albumPlayer.release()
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
        leavingPage = false
        binding.pairingOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        binding.btnCloseOverlay.visibility =
            if (visible && currentUrl.isNotEmpty()) View.VISIBLE else View.GONE
        // On a touchscreen phone/tablet, keep a floating quick-return button when overlay is hidden;
        // on a real Sony TV, keep 100% pure immersive zero-chrome view.
        binding.btnFloatingTouchMenu.visibility =
            if (!visible && isTouchDevice) View.VISIBLE else View.GONE
        // The remote's OK button acts on whatever has focus.
        if (!visible) binding.webView.requestFocus() else if (currentUrl.isNotEmpty()) binding.btnCloseOverlay.requestFocus()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this) {
            val overlayVisible = binding.pairingOverlay.visibility == View.VISIBLE
            when {
                !overlayVisible && binding.webView.canGoBack() -> binding.webView.goBack()
                !overlayVisible -> {
                    setOverlayVisible(true)
                    leavingPage = true
                    showExitTip()
                }
                // Back led here from a page, so pressing it again continues out of the app.
                leavingPage -> finish()
                currentUrl.isNotEmpty() -> setOverlayVisible(false)
                System.currentTimeMillis() - lastBackPressMs < EXIT_WINDOW_MS -> finish()
                else -> {
                    lastBackPressMs = System.currentTimeMillis()
                    showExitTip()
                }
            }
        }
    }

    private fun showExitTip() {
        val tip = if (isTouchDevice) R.string.exit_again_touch else R.string.exit_again
        Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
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

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/files/") { path ->
                fileStore.find(path)?.let { WebResourceResponse(mimeOf(it.name), null, it.inputStream()) }
            }
            .build()

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                binding.progressBar.visibility = View.VISIBLE
                currentUrl = pageUrl(url)
                albumPlayer.onPageStarted(currentUrl)
                pushStateToClients()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                binding.progressBar.visibility = View.GONE
                currentUrl = pageUrl(url)
                currentTitle = view.title.orEmpty()
                albumPlayer.onPageFinished(currentUrl)
                if (url == BLANK_PAGE) view.clearHistory()
                // Going back can reach an album page whose phone has stopped casting.
                if (albumPlayer.isAlbum(currentUrl) && !albumPlayer.isActive && view.canGoBack()) view.goBack()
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
        val address = "${NetworkUtils.getLocalIpv4Address()}:${AppConfig.HTTP_PORT}"
        binding.tvDeviceName.text = AppConfig.deviceName(this)
        binding.tvAddressText.text = address
        binding.qrImageView.setImageBitmap(QrCodeGenerator.generate("http://$address", 400))

        binding.btnSwitchToPhone.visibility = if (isTouchDevice) View.VISIBLE else View.GONE
        binding.btnSwitchToPhone.setOnClickListener { switchBackToPhoneMode() }
        binding.btnFloatingTouchMenu.setOnClickListener { switchBackToPhoneMode() }
        binding.btnCloseOverlay.setOnClickListener { setOverlayVisible(false) }

        updateConnectionBadge()
    }

    private fun updateConnectionBadge() {
        val connected = connectedClients > 0
        binding.tvStatusDot.setBackgroundResource(
            if (connected) R.drawable.dot_status_online else R.drawable.dot_status_searching
        )
        binding.tvWaitTitle.setText(if (connected) R.string.tv_connected_title else R.string.tv_wait_title)
        binding.tvWaitHint.setText(if (connected) R.string.tv_connected_hint else R.string.tv_wait_hint)
    }

    private fun sendNotice(message: AppMessage, argument: String) {
        server.broadcast(message.writeTo(JSONObject().put("type", "notice"), this, "message", argument))
    }

    private fun showNotice(text: String) {
        binding.tvNotice.text = text
        binding.tvNotice.visibility = View.VISIBLE
        binding.tvNotice.removeCallbacks(hideNotice)
        binding.tvNotice.postDelayed(hideNotice, NOTICE_MS)
    }

    override fun openFile(file: File) {
        if (!inForeground) throw UserError(AppMessage.OPEN_TV_APP)
        val url = when (kindOf(file.name)) {
            Kind.WEB -> LOCAL_PAGE_PREFIX + Uri.encode(file.name)
            Kind.IMAGE, Kind.VIDEO -> viewerPrefix + Uri.encode(file.name)
            else -> throw UserError(AppMessage.CANNOT_OPEN)
        }
        runOnUiThread { openUrl(url) }
    }

    override fun installFile(file: File) {
        if (!inForeground) throw UserError(AppMessage.OPEN_TV_APP)
        apkInstaller.install(file)
    }

    override fun checkInstall() {
        if (!inForeground) throw UserError(AppMessage.OPEN_TV_APP)
        apkInstaller.checkPermission()
    }

    override fun installStream(name: String, size: Long, input: InputStream) {
        checkInstall()
        apkInstaller.install(name, size, input)
    }

    override fun onPlaybackFailed(name: String) {
        sendNotice(AppMessage.PLAYBACK_FAILED, name)
    }

    private fun hostOf(client: Any): String? =
        (client as? WebSocket)?.remoteSocketAddress?.address?.hostAddress

    private fun showAlbum(client: Any, cmd: JSONObject) {
        // The address comes from the connection itself, so a phone can only offer its own files.
        val host = hostOf(client) ?: return
        setOverlayVisible(false)
        albumPlayer.show(host, cmd)
    }

    private fun controlAlbum(cmd: JSONObject) {
        val action = cmd.optString("action")
        if (action != "close") {
            albumPlayer.control(action, cmd.optLong("value"))
        } else if (albumPlayer.isAlbum(currentUrl)) {
            if (binding.webView.canGoBack()) {
                binding.webView.goBack()
            } else {
                currentUrl = ""
                binding.webView.loadUrl(BLANK_PAGE)
                setOverlayVisible(true)
            }
        }
    }

    override fun onFileReceived(file: File) {
        val text = when (kindOf(file.name)) {
            Kind.APK -> R.string.received_apk
            Kind.WEB, Kind.IMAGE, Kind.VIDEO -> R.string.received_openable
            Kind.OTHER -> R.string.received_file
        }
        runOnUiThread { if (!isDestroyed) showNotice(getString(text, file.name)) }
    }

    override fun onFilesChanged() {
        server.broadcast(JSONObject().put("type", "files_changed"))
    }

    private fun pageUrl(url: String?) = if (url == BLANK_PAGE) "" else url.orEmpty()

    private fun localFileName(url: String): String? = when {
        url.startsWith(LOCAL_PAGE_PREFIX) -> Uri.parse(url).lastPathSegment
        url.startsWith(viewerPrefix) -> Uri.parse(url).getQueryParameter("name")
        else -> null
    }

    private fun openUrl(url: String) {
        currentUrl = url
        currentTitle = ""
        setOverlayVisible(false)
        binding.webView.loadUrl(url)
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
                    openUrl(WebAddress.resolveLocalhost(WebAddress.complete(rawUrl), hostOf(client)))
                }
            }
            "album_show" -> showAlbum(client, cmd)
            "album_control" -> controlAlbum(cmd)
            "cursor_move" -> inputBridge.moveCursor(
                cmd.optDouble("dx", 0.0).toFloat(),
                cmd.optDouble("dy", 0.0).toFloat()
            )
            "cursor_to" -> inputBridge.moveCursorTo(
                cmd.optDouble("x", 0.0).toFloat(),
                cmd.optDouble("y", 0.0).toFloat()
            )
            "wheel" -> inputBridge.turnWheel(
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
            "type" -> {
                val text = cmd.optString("text")
                if (text.isNotEmpty()) inputBridge.typeText(text)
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
                    if (isDesktopMode) R.string.now_desktop_page else R.string.now_mobile_page,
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
            put("file", localFileName(currentUrl) ?: "")
            put("album", albumPlayer.isAlbum(currentUrl))
            put("canGoBack", binding.webView.canGoBack())
            put("canGoForward", binding.webView.canGoForward())
            put("desktopMode", isDesktopMode)
            put("zoom", zoomPercent)
        }
        server.broadcast(state)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO) {
            handleNavCommand("toggle_pairing")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
