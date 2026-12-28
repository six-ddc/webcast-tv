package com.webcast.app.phone

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.webcast.app.R
import com.webcast.app.core.AppConfig
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.databinding.ActivityPhoneRemoteBinding
import com.webcast.app.tv.TvReceiverActivity
import org.json.JSONObject
import java.util.regex.Pattern

class PhoneRemoteActivity : AppCompatActivity(), RemoteSessionManager.UiObserver, ApkUploader.Listener {

    companion object {
        private val URL_PATTERN = Pattern.compile("(https?://[^\\s]+)", Pattern.CASE_INSENSITIVE)
        private const val STATE_URL_DRAFT = "state_url_draft"
        private const val STATE_TEXT_DRAFT = "state_text_draft"
    }

    private lateinit var binding: ActivityPhoneRemoteBinding
    private val wsClient get() = RemoteSessionManager.wsClient
    private var pendingSharedUrl: String? = null

    private val apkPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val host = wsClient.currentEndpoint?.substringBeforeLast(":")
        when {
            uri == null -> Unit
            host == null -> onUploadMessage("还没有连接电视")
            else -> ApkUploader.start(this, uri, host, AppConfig.HTTP_PORT)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RemoteSessionManager.ensureInitialized(this)

        binding = ActivityPhoneRemoteBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState != null) {
            binding.etUrl.setText(savedInstanceState.getString(STATE_URL_DRAFT, ""))
            binding.etRemoteText.setText(savedInstanceState.getString(STATE_TEXT_DRAFT, ""))
        }

        setupUi()
        if (savedInstanceState == null) {
            handleIncomingShareIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL_DRAFT, binding.etUrl.text?.toString().orEmpty())
        outState.putString(STATE_TEXT_DRAFT, binding.etRemoteText.text?.toString().orEmpty())
    }

    override fun onStart() {
        super.onStart()
        RemoteSessionManager.attachObserver(this)
        ApkUploader.listener = this
    }

    override fun onStop() {
        RemoteSessionManager.detachObserver(this)
        if (ApkUploader.listener === this) ApkUploader.listener = null
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    override fun onConnectionChanged(connected: Boolean, label: String) {
        binding.tvConnectionStatus.text = label
        binding.statusDot.setBackgroundResource(
            if (connected) R.drawable.dot_status_online else R.drawable.dot_status_searching
        )
        binding.tvConnectionStatus.setTextColor(
            if (connected) 0xFF10B981.toInt() else 0xFFF59E0B.toInt()
        )
        if (connected && pendingSharedUrl != null) {
            val url = pendingSharedUrl!!
            pendingSharedUrl = null
            castUrl(url)
        }
    }

    override fun onTvStateUpdated(state: JSONObject) {
        val title = state.optString("title").ifEmpty { state.optString("url") }
        if (title.isNotEmpty()) {
            binding.tvCurrentPage.text = "正在电视展示：$title"
        }
        val desktop = state.optBoolean("desktopMode", true)
        binding.btnToggleUa.text = if (desktop) "桌面版" else "移动版"
    }

    override fun onDevicesUpdated(devices: List<DiscoveredTv>) {
        binding.btnSelectTv.text = if (devices.isNotEmpty()) "设备 (${devices.size})" else "设备"
    }

    override fun onInstallStatus(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onUploadProgress(percent: Int?) {
        binding.btnInstallApk.text = if (percent == null) "安装 APK 到电视" else "正在传输 $percent% · 点此取消"
    }

    override fun onUploadMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun onInstallApkClicked() {
        if (ApkUploader.isUploading) {
            ApkUploader.cancel()
        } else if (!wsClient.isConnected) {
            onUploadMessage("还没有连接电视")
        } else {
            // Many file managers do not label APKs correctly, so every file type stays selectable.
            apkPicker.launch(arrayOf("*/*"))
        }
    }

    private fun setupUi() {
        binding.btnInstallApk.setOnClickListener { onInstallApkClicked() }

        binding.btnSelectTv.setOnClickListener {
            RemoteSessionManager.rescan()
            showTvPickerDialog()
        }

        binding.btnSwitchToTv.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("切换到电视接收端模式？")
                .setMessage("电视接收端用于大屏展示网页。切换后可随时点击右上角「← 切回手机遥控端」返回，支持横竖屏与分屏自适应。")
                .setPositiveButton("切换") { _, _ ->
                    AppConfig.setModeOverride(this, AppConfig.AppMode.TV)
                    startActivity(Intent(this, TvReceiverActivity::class.java))
                    finish()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.btnCastUrl.setOnClickListener {
            val url = binding.etUrl.text.toString().trim()
            if (url.isNotEmpty()) castUrl(url)
        }

        binding.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val url = binding.etUrl.text.toString().trim()
                if (url.isNotEmpty()) castUrl(url)
                true
            } else false
        }

        binding.btnPasteCast.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (clipText.isNullOrEmpty()) {
                Toast.makeText(this, "剪贴板里还没有网址", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val extracted = extractUrl(clipText) ?: clipText
            binding.etUrl.setText(extracted)
            castUrl(extracted)
        }

        binding.trackpadView.listener = object : TrackpadView.Listener {
            override fun onMove(dx: Float, dy: Float) { wsClient.moveCursor(dx, dy) }
            override fun onLeftClick() { wsClient.clickCursor() }
            override fun onRightClick() { wsClient.rightClickCursor() }
            override fun onDragStart() { wsClient.startDrag() }
            override fun onDragEnd() { wsClient.endDrag() }
            override fun onScroll(dx: Float, dy: Float) { wsClient.scroll(dx, dy) }
        }

        binding.btnOpenMirror.setOnClickListener {
            startActivity(Intent(this, MirrorActivity::class.java))
        }

        binding.btnMouseLeft.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            wsClient.clickCursor()
        }
        binding.btnMouseRight.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            wsClient.rightClickCursor()
        }

        binding.btnSendText.setOnClickListener { sendInputText(submit = false) }
        binding.btnSendEnter.setOnClickListener { sendInputText(submit = true) }
        binding.etRemoteText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendInputText(submit = true)
                true
            } else false
        }

        binding.btnBack.setOnClickListener { wsClient.sendNav("back") }
        binding.btnForward.setOnClickListener { wsClient.sendNav("forward") }
        binding.btnReload.setOnClickListener { wsClient.sendNav("reload") }
        binding.btnToggleUa.setOnClickListener { wsClient.sendNav("toggle_ua") }
        binding.btnKeyLeft.setOnClickListener { wsClient.sendKey("ArrowLeft") }
        binding.btnKeyUp.setOnClickListener { wsClient.sendKey("ArrowUp") }
        binding.btnKeyDown.setOnClickListener { wsClient.sendKey("ArrowDown") }
        binding.btnKeyRight.setOnClickListener { wsClient.sendKey("ArrowRight") }
        binding.btnKeyBackspace.setOnClickListener { wsClient.sendKey("Backspace") }
        binding.btnKeySpace.setOnClickListener { wsClient.sendKey("Space") }
        binding.btnKeyEsc.setOnClickListener { wsClient.sendKey("Escape") }
        binding.btnToggleQr.setOnClickListener { wsClient.sendNav("toggle_pairing") }
    }

    private fun sendInputText(submit: Boolean) {
        val txt = binding.etRemoteText.text.toString()
        if (txt.isNotEmpty()) {
            wsClient.inputText(txt, submit)
            binding.etRemoteText.setText("")
        } else if (submit) {
            wsClient.sendKey("Enter")
        }
    }

    private fun castUrl(url: String) {
        if (!wsClient.isConnected) {
            pendingSharedUrl = url
            RemoteSessionManager.rescan()
            Toast.makeText(this, "正在搜索电视，连上后将自动投屏", Toast.LENGTH_SHORT).show()
            return
        }
        wsClient.openUrl(url)
        Toast.makeText(this, "已投屏到电视", Toast.LENGTH_SHORT).show()
    }

    private fun showTvPickerDialog() {
        val tvList = RemoteSessionManager.discoveredTvs.values.toList()
        val items = tvList.map { "${it.name} (${it.host})" } + "重新扫描局域网" + "手动输入电视 IP..."
        AlertDialog.Builder(this)
            .setTitle("选择局域网内的电视")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which < tvList.size -> {
                        val tv = tvList[which]
                        wsClient.connect(tv.endpoint, tv.name)
                    }
                    which == tvList.size -> {
                        RemoteSessionManager.discoveredTvs.clear()
                        RemoteSessionManager.rescan()
                        Toast.makeText(this, "正在扫描同一局域网下的电视...", Toast.LENGTH_SHORT).show()
                    }
                    else -> showManualIpDialog()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showManualIpDialog() {
        val input = EditText(this).apply { hint = "例如 192.168.1.88" }
        AlertDialog.Builder(this)
            .setTitle("手动连接电视")
            .setView(input)
            .setPositiveButton("连接") { _, _ ->
                val ep = input.text.toString().trim()
                if (ep.isNotEmpty()) wsClient.connect(ep)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val url = extractUrl(sharedText) ?: return
            binding.etUrl.setText(url)
            if (wsClient.isConnected) castUrl(url) else pendingSharedUrl = url
        }
    }

    private fun extractUrl(text: String): String? {
        val matcher = URL_PATTERN.matcher(text)
        return if (matcher.find()) matcher.group(1) else null
    }
}
