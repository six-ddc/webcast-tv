package com.webcast.app.phone

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.widget.doAfterTextChanged
import com.webcast.app.R
import com.webcast.app.core.DiscoveredTv
import com.webcast.app.core.WebAddress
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
    }

    private lateinit var binding: ActivityPhoneRemoteBinding
    private lateinit var history: HistoryStore
    private var pendingUrl: String? = null
    private var pendingFiles: ArrayList<Uri>? = null
    private var pendingMedia: List<AlbumItem>? = null
    private var tvState: JSONObject? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) sendFiles(listOf(uri))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RemoteSessionManager.ensureInitialized(this)
        history = HistoryStore.get(this)
        binding = ActivityPhoneRemoteBinding.inflate(layoutInflater)
        showContent(binding.root)

        setupUi()
        if (savedInstanceState != null) {
            binding.etUrl.setText(savedInstanceState.getString(STATE_URL_DRAFT, ""))
            pendingUrl = savedInstanceState.getString(STATE_PENDING_URL)
            pendingFiles =
                BundleCompat.getParcelableArrayList(savedInstanceState, STATE_PENDING_FILES, Uri::class.java)
        } else {
            handleShareIntent(intent)
        }
    }

    override fun onStart() {
        super.onStart()
        showHistoryHint()
        showPage()
        binding.tvAlbumHint.text = getString(if (AlbumSession.isActive) R.string.album_active else R.string.album_hint)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL_DRAFT, binding.etUrl.text?.toString().orEmpty())
        outState.putString(STATE_PENDING_URL, pendingUrl)
        outState.putParcelableArrayList(STATE_PENDING_FILES, pendingFiles)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun setupUi() {
        binding.btnSelectTv.setOnClickListener { DeviceSheet(this).show() }
        binding.btnRescan.setOnClickListener {
            RemoteSessionManager.rescan()
            toast(R.string.searching_tv)
        }
        binding.btnManualIp.setOnClickListener { DeviceSheet.askForIp(this) }

        binding.btnBack.setOnClickListener { wsClient.sendNav("back") }
        binding.btnForward.setOnClickListener { wsClient.sendNav("forward") }
        binding.btnReload.setOnClickListener { wsClient.sendNav("reload") }
        binding.btnMore.setOnClickListener { showMoreMenu(it) }
        binding.btnFavorite.setOnClickListener { toggleFavorite() }

        binding.screenBox.setOnClickListener { openMirror() }
        binding.btnOpenMirror.setOnClickListener { openMirror() }
        binding.btnTrackpad.setOnClickListener { startActivity(Intent(this, TrackpadActivity::class.java)) }
        binding.btnFiles.setOnClickListener { startActivity(Intent(this, FilesActivity::class.java)) }
        binding.btnHistory.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }
        binding.btnAlbum.setOnClickListener { startActivity(Intent(this, AlbumActivity::class.java)) }
        binding.tvTrackpadHint.setText(R.string.trackpad_hint)

        // File managers often mislabel files, so every type stays selectable.
        binding.btnPickFile.setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        binding.etUrl.doAfterTextChanged { text ->
            binding.btnCastUrl.setText(if (text.isNullOrBlank()) R.string.paste else R.string.cast)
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

    override fun onConnectionChanged(connected: Boolean, label: Int) {
        binding.tvDeviceName.text = wsClient.currentName.ifEmpty { getString(R.string.no_tv) }
        binding.tvConnectionStatus.setText(label)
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
        pendingMedia?.let {
            pendingMedia = null
            showShared(it)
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
            binding.btnBack, binding.btnForward, binding.btnReload, binding.btnFavorite, binding.btnMore
        )) {
            button.isEnabled = hasPage
        }
        if (hasPage) {
            val state = tvState ?: return
            binding.tvPageTitle.text = if (state.optBoolean("album")) {
                getString(R.string.album)
            } else {
                state.optString("title").ifEmpty { getString(R.string.page_loading) }
            }
            binding.tvPageHost.text =
                when {
                    state.optBoolean("album") -> getString(R.string.album_not_saved)
                    state.optString("file").isNotEmpty() -> getString(R.string.tv_files)
                    else -> HistoryStore.hostOf(url)
                }
            // Album items are only available while casting, so there is nothing to save.
            binding.btnFavorite.isEnabled = !state.optBoolean("album")
            binding.btnBack.isEnabled = state.optBoolean("canGoBack")
            binding.btnForward.isEnabled = state.optBoolean("canGoForward")
        } else {
            binding.tvPageTitle.setText(R.string.no_page)
            binding.tvPageHost.setText(R.string.no_page_hint)
        }
        for (button in listOf(
            binding.btnBack, binding.btnForward, binding.btnReload, binding.btnFavorite, binding.btnMore
        )) {
            button.alpha = if (button.isEnabled) 1f else 0.35f
        }
        val favorite = history.find(url)?.favorite == true
        binding.btnFavorite.setImageResource(if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star)
        binding.btnFavorite.contentDescription = getString(if (favorite) R.string.favorite_remove else R.string.favorite_add)
    }

    private fun showHistoryHint() {
        val today = history.entries.count { Dates.isToday(it.openedAt) }
        binding.tvHistoryHint.text = if (today > 0) resources.getQuantityString(R.plurals.today_count, today, today) else ""
    }

    private fun showUrlHint(connected: Boolean) {
        binding.tvUrlHint.visibility = if (connected) View.GONE else View.VISIBLE
        binding.tvUrlHint.text = when {
            pendingMedia != null -> getString(R.string.pending_media)
            pendingFiles != null -> getString(R.string.pending_files)
            pendingUrl != null -> getString(R.string.pending_url, pendingUrl)
            else -> getString(R.string.pending_default)
        }
    }

    private fun refreshStorage() {
        TvApi.list { result ->
            if (isDestroyed) return@list
            binding.tvFilesHint.text = result.getOrNull()
                ?.let { getString(R.string.space_free, Formatter.formatShortFileSize(this, it.free)) }.orEmpty()
        }
    }

    private fun showMoreMenu(anchor: View) {
        val desktop = tvState?.optBoolean("desktopMode", true) != false
        PopupMenu(this, anchor).apply {
            menu.add(if (desktop) R.string.use_mobile_page else R.string.use_desktop_page).setOnMenuItemClickListener {
                wsClient.sendNav("toggle_ua")
                true
            }
            show()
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
        toast(if (favorite) R.string.favorite_added else R.string.favorite_removed)
        showPage()
    }

    private fun pasteUrl() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        if (text.isNullOrEmpty()) {
            toast(R.string.clipboard_empty)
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
        val url = WebAddress.complete(input)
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
            val items = files.map { MediaLibrary.describe(this, it) }
            val isMedia = items.all { it.isVideo || it.type.startsWith("image/") }
            if (isMedia) showShared(items) else sendFiles(files)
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

    /** Shows shared photos and videos on the TV without copying them there. */
    private fun showShared(items: List<AlbumItem>) {
        if (!wsClient.isConnected) {
            pendingMedia = items
            RemoteSessionManager.rescan()
            showUrlHint(connected = false)
            return
        }
        AlbumSession.start(this, items, 0)
        startActivity(Intent(this, AlbumActivity::class.java))
    }

    private fun extractUrl(text: String): String? {
        val matcher = URL_PATTERN.matcher(text)
        return if (matcher.find()) matcher.group(1) else null
    }

    override fun onDevicesUpdated(devices: List<DiscoveredTv>) = Unit
}
