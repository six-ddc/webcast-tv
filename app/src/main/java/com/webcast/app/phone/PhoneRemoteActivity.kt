package com.webcast.app.phone

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.widget.doAfterTextChanged
import com.webcast.app.R
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.databinding.ActivityPhoneRemoteBinding
import org.json.JSONObject
import java.util.regex.Pattern

/** Home: what the TV shows, and the ways to control it. */
class PhoneRemoteActivity : RemoteActivity() {

    companion object {
        private val URL_PATTERN = Pattern.compile("(https?://[^\\s]+)", Pattern.CASE_INSENSITIVE)
        private const val STATE_URL_DRAFT = "state_url_draft"
        private const val STATE_PENDING_URL = "state_pending_url"
        private const val STATE_PENDING_FILES = "state_pending_files"
        private const val STATE_PENDING_VIDEO = "state_pending_video"
    }

    private lateinit var binding: ActivityPhoneRemoteBinding
    private lateinit var history: HistoryStore
    private var pendingUrl: String? = null
    private var pendingFiles: ArrayList<Uri>? = null
    private var pendingVideo: Uri? = null
    private var tvState: JSONObject? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) sendFiles(listOf(uri))
    }

    private val videoPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) playFromPhone(uri)
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RemoteSessionManager.ensureInitialized(this)
        history = HistoryStore.get(this)
        binding = ActivityPhoneRemoteBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupUi()
        if (savedInstanceState != null) {
            binding.etUrl.setText(savedInstanceState.getString(STATE_URL_DRAFT, ""))
            pendingUrl = savedInstanceState.getString(STATE_PENDING_URL)
            pendingFiles =
                BundleCompat.getParcelableArrayList(savedInstanceState, STATE_PENDING_FILES, Uri::class.java)
            pendingVideo = BundleCompat.getParcelable(savedInstanceState, STATE_PENDING_VIDEO, Uri::class.java)
        } else {
            handleShareIntent(intent)
        }
    }

    override fun onStart() {
        super.onStart()
        showHistoryHint()
        showPage()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL_DRAFT, binding.etUrl.text?.toString().orEmpty())
        outState.putString(STATE_PENDING_URL, pendingUrl)
        outState.putParcelableArrayList(STATE_PENDING_FILES, pendingFiles)
        outState.putParcelable(STATE_PENDING_VIDEO, pendingVideo)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun setupUi() {
        binding.btnSelectTv.setOnClickListener { DeviceSheet(this).show() }
        binding.btnRescan.setOnClickListener {
            RemoteSessionManager.rescan()
            toast("正在查找电视")
        }
        binding.btnManualIp.setOnClickListener { DeviceSheet.askForIp(this) }

        binding.btnBack.setOnClickListener { wsClient.sendNav("back") }
        binding.btnForward.setOnClickListener { wsClient.sendNav("forward") }
        binding.btnReload.setOnClickListener { wsClient.sendNav("reload") }
        binding.btnToggleUa.setOnClickListener { wsClient.sendNav("toggle_ua") }
        binding.btnFavorite.setOnClickListener { toggleFavorite() }

        binding.screenBox.setOnClickListener { openMirror() }
        binding.btnOpenMirror.setOnClickListener { openMirror() }
        binding.btnTrackpad.setOnClickListener { startActivity(Intent(this, TrackpadActivity::class.java)) }
        binding.btnFiles.setOnClickListener { startActivity(Intent(this, FilesActivity::class.java)) }
        binding.btnHistory.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }
        binding.btnPlayVideo.setOnClickListener { videoPicker.launch(arrayOf("video/*")) }
        binding.tvPlayVideoHint.text = "不用传到电视"
        binding.tvTrackpadHint.text = "看着电视操作"

        // File managers often mislabel files, so every type stays selectable.
        binding.btnPickFile.setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        binding.etUrl.doAfterTextChanged { text ->
            binding.btnCastUrl.text = if (text.isNullOrBlank()) "粘贴" else "投屏"
        }
        binding.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                castTypedUrl()
                true
            } else {
                false
            }
        }
        binding.btnCastUrl.setOnClickListener {
            if (binding.etUrl.text.isNullOrBlank()) pasteUrl() else castTypedUrl()
        }
    }

    override fun onConnectionChanged(connected: Boolean, label: String) {
        binding.tvDeviceName.text = wsClient.currentName.ifEmpty { "还没连接电视" }
        binding.tvConnectionStatus.text = label
        binding.statusDot.setBackgroundResource(
            if (connected) R.drawable.dot_status_online else R.drawable.dot_status_searching
        )
        binding.connectedGroup.visibility = if (connected) View.VISIBLE else View.GONE
        binding.offlineGroup.visibility = if (connected) View.GONE else View.VISIBLE
        showUrlHint(connected)
        showPage()
        if (!connected) return
        refreshStorage()
        pendingUrl?.let {
            pendingUrl = null
            castUrl(it)
        }
        pendingFiles?.let {
            pendingFiles = null
            sendFiles(it)
        }
        pendingVideo?.let {
            pendingVideo = null
            playFromPhone(it)
        }
    }

    override fun onTvStateUpdated(state: JSONObject) {
        tvState = state
        showPage()
        showHistoryHint()
    }

    override fun onFilesChanged() = refreshStorage()

    private fun currentUrl(): String = tvState?.let { HistoryStore.urlOf(it) }.orEmpty()

    private fun showPage() {
        val url = if (wsClient.isConnected) currentUrl() else ""
        val picture = LastScreen.get(this, url)
        binding.ivScreen.setImageBitmap(picture)
        binding.ivScreen.visibility = if (picture != null) View.VISIBLE else View.GONE

        val hasPage = url.isNotEmpty()
        for (button in listOf(
            binding.btnBack, binding.btnForward, binding.btnReload, binding.btnToggleUa, binding.btnFavorite
        )) {
            button.isEnabled = hasPage
        }
        if (hasPage) {
            val state = tvState ?: return
            binding.tvPageTitle.text = state.optString("title").ifEmpty { "正在打开" }
            binding.tvPageHost.text =
                when {
                    state.optBoolean("streaming") -> "手机里的视频"
                    state.optString("file").isNotEmpty() -> "电视文件"
                    else -> HistoryStore.hostOf(url)
                }
            // The address of a phone video stops working after playback, so it is not worth saving.
            binding.btnFavorite.isEnabled = !state.optBoolean("streaming")
            binding.btnBack.isEnabled = state.optBoolean("canGoBack")
            binding.btnForward.isEnabled = state.optBoolean("canGoForward")
        } else {
            binding.tvPageTitle.text = "还没打开网页"
            binding.tvPageHost.text = "在下面输入网址，或者从电视文件里打开"
        }
        for (button in listOf(
            binding.btnBack, binding.btnForward, binding.btnReload, binding.btnToggleUa, binding.btnFavorite
        )) {
            button.alpha = if (button.isEnabled) 1f else 0.35f
        }
        val favorite = history.find(url)?.favorite == true
        binding.btnFavorite.setImageResource(if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star)
        binding.btnFavorite.contentDescription = if (favorite) "从常用中移除" else "加入常用"
    }

    private fun showHistoryHint() {
        val today = history.entries.count { Dates.day(it.openedAt) == "今天" }
        binding.tvHistoryHint.text = if (today > 0) "今天 $today 个" else ""
    }

    private fun showUrlHint(connected: Boolean) {
        binding.tvUrlHint.visibility = if (connected) View.GONE else View.VISIBLE
        binding.tvUrlHint.text = when {
            pendingVideo != null -> "连上后会自动播放视频"
            pendingFiles != null -> "连上后会自动把文件传到电视"
            pendingUrl != null -> "连上后会自动打开：$pendingUrl"
            else -> "现在输入的网址，连上后会自动打开"
        }
    }

    private fun refreshStorage() {
        TvApi.list { result ->
            if (isDestroyed) return@list
            binding.tvFilesHint.text = result.getOrNull()
                ?.let { "可用 ${Formatter.formatShortFileSize(this, it.free)}" }.orEmpty()
        }
    }

    private fun openMirror() {
        if (wsClient.isConnected) startActivity(Intent(this, MirrorActivity::class.java))
    }

    private fun toggleFavorite() {
        val url = currentUrl()
        if (url.isEmpty()) return
        val favorite = history.find(url)?.favorite != true
        history.setFavorite(url, binding.tvPageTitle.text.toString(), favorite)
        toast(if (favorite) "已加入常用" else "已从常用中移除")
        showPage()
    }

    private fun pasteUrl() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        if (text.isNullOrEmpty()) {
            toast("还没有复制网址")
            return
        }
        binding.etUrl.setText(extractUrl(text) ?: text)
        binding.etUrl.setSelection(binding.etUrl.text.length)
    }

    private fun castTypedUrl() {
        val typed = binding.etUrl.text.toString().trim()
        if (typed.isEmpty()) return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(binding.etUrl.windowToken, 0)
        binding.etUrl.clearFocus()
        binding.etUrl.setText("")
        castUrl(typed)
    }

    private fun castUrl(input: String) {
        val url = if (input.contains("://")) input else "https://$input"
        if (!wsClient.isConnected) {
            pendingUrl = url
            RemoteSessionManager.rescan()
            showUrlHint(connected = false)
            return
        }
        history.add(url)
        wsClient.openUrl(url)
        showHistoryHint()
    }

    private fun handleShareIntent(intent: Intent?) {
        val files = sharedFiles(intent ?: return)
        if (files.isNotEmpty()) {
            val single = files.singleOrNull()
            if (single != null && isVideo(single)) playFromPhone(single) else sendFiles(files)
            return
        }
        if (intent.action != Intent.ACTION_SEND) return
        val url = extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT) ?: return) ?: return
        castUrl(url)
    }

    private fun sharedFiles(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND ->
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        Intent.ACTION_VIEW -> listOfNotNull(intent.data)
        else -> emptyList()
    }

    private fun isVideo(uri: Uri) =
        FileInfo.typeOf(this, uri, FileInfo.read(this, uri).name).startsWith("video/")

    /** One APK installs without being saved. Anything else is saved, and opened if it is the only file. */
    private fun sendFiles(files: List<Uri>) {
        if (!wsClient.isConnected) {
            pendingFiles = ArrayList(files)
            RemoteSessionManager.rescan()
            showUrlHint(connected = false)
            return
        }
        val single = files.singleOrNull()
        val name = single?.let { FileInfo.read(this, it).name }.orEmpty()
        val action = when {
            single == null -> FileUploader.Action.SAVE
            name.endsWith(".apk", ignoreCase = true) -> FileUploader.Action.INSTALL
            else -> FileUploader.Action.OPEN
        }
        FileUploader.add(this, files, action)
        startActivity(Intent(this, FilesActivity::class.java))
    }

    /** Plays a video without copying it to the TV. */
    private fun playFromPhone(uri: Uri) {
        if (!wsClient.isConnected) {
            pendingVideo = uri
            RemoteSessionManager.rescan()
            showUrlHint(connected = false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // Playback works either way. The notification only adds a way to stop it.
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        StreamService.play(this, uri)
        toast("正在电视上播放，手机请保持连接 Wi-Fi")
    }

    private fun extractUrl(text: String): String? {
        val matcher = URL_PATTERN.matcher(text)
        return if (matcher.find()) matcher.group(1) else null
    }

    override fun onDevicesUpdated(devices: List<DiscoveredTv>) = Unit
}
