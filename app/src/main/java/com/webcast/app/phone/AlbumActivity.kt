package com.webcast.app.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.webcast.app.R
import com.webcast.app.databinding.ActivityAlbumBinding
import com.webcast.app.databinding.ItemAlbumBinding
import com.webcast.app.databinding.ItemFolderBinding
import com.webcast.app.databinding.SheetFoldersBinding
import kotlin.concurrent.thread

/** The phone's album. Tap a photo or video to show it on the TV, then control it below. */
class AlbumActivity : RemoteActivity(), AlbumSession.Listener {

    private companion object {
        const val STATE_FOLDER = "state_folder"
        const val SKIP_MS = 10_000L
        const val MIN_CELL_DP = 110
    }

    private lateinit var binding: ActivityAlbumBinding
    private val adapter = AlbumAdapter()
    private var folders: List<AlbumFolder> = emptyList()
    private var folderName = ""
    private var shown: List<AlbumItem> = emptyList()
    private var markedUri: Uri? = null
    private var seeking = false
    private var askedBefore = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        load()
    }
    // Casting works either way. The notification only adds a way to stop it.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        folderName = savedInstanceState?.getString(STATE_FOLDER).orEmpty()
        binding = ActivityAlbumBinding.inflate(layoutInflater)
        showContent(binding.root)
        setupGrid()
        setupControls()
        if (savedInstanceState == null && MediaLibrary.access(this) == MediaLibrary.Access.NONE) askForAccess()
    }

    override fun onStart() {
        super.onStart()
        AlbumSession.listener = this
        onAlbumChanged()
        load()
    }

    override fun onStop() {
        if (AlbumSession.listener === this) AlbumSession.listener = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_FOLDER, folderName)
    }

    private fun setupGrid() {
        val metrics = resources.displayMetrics
        val columns = (metrics.widthPixels / (MIN_CELL_DP * metrics.density)).toInt().coerceAtLeast(3)
        val gap = (3 * metrics.density).toInt()
        binding.grid.layoutManager = GridLayoutManager(this, columns)
        binding.grid.adapter = adapter
        binding.grid.setHasFixedSize(true)
        binding.grid.itemAnimator = null
        binding.grid.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(out: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val column = parent.getChildAdapterPosition(view) % columns
                out.set(column * gap / columns, 0, gap - (column + 1) * gap / columns, gap)
            }
        })
    }

    private fun setupControls() {
        binding.btnUp.setOnClickListener { finish() }
        binding.btnFolder.setOnClickListener { if (folders.isNotEmpty()) chooseFolder() }
        binding.btnStop.setOnClickListener { AlbumSession.stop() }
        binding.btnAllow.setOnClickListener { askForAccess() }
        binding.btnMoreAccess.setOnClickListener { askForAccess() }
        binding.btnPrevious.setOnClickListener { AlbumSession.show(AlbumSession.index - 1) }
        binding.btnNext.setOnClickListener { AlbumSession.show(AlbumSession.index + 1) }
        binding.btnPause.setOnClickListener { AlbumSession.togglePause() }
        binding.btnRewind.setOnClickListener { AlbumSession.seekTo(AlbumSession.playback.positionMs - SKIP_MS) }
        binding.btnForward.setOnClickListener { AlbumSession.seekTo(AlbumSession.playback.positionMs + SKIP_MS) }
        binding.btnAuto.setOnClickListener { AlbumSession.setAutoAdvance(!AlbumSession.autoAdvance) }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.tvPosition.text = time(progress.toLong())
            }
            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                AlbumSession.seekTo(bar.progress.toLong())
            }
        })
    }

    private fun askForAccess() {
        val denied = MediaLibrary.access(this) == MediaLibrary.Access.NONE
        if (denied && askedBefore && !shouldShowRequestPermissionRationale(MediaLibrary.permissions.first())) {
            // Android no longer shows its dialog after repeated refusals.
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
            return
        }
        askedBefore = true
        permission.launch(MediaLibrary.permissions)
    }

    private fun load() {
        val access = MediaLibrary.access(this)
        binding.partialGroup.visibility =
            if (access == MediaLibrary.Access.PARTIAL) View.VISIBLE else View.GONE
        if (access == MediaLibrary.Access.NONE) {
            showEmpty("允许访问照片和视频后，点一下就能投到电视。\n内容不会存到电视。", canAllow = true)
            return
        }
        thread(name = "MediaLibrary") {
            val result = try { MediaLibrary.load(applicationContext) } catch (_: Exception) { emptyList() }
            val loaded = MediaLibrary.folders(result)
            runOnUiThread { if (!isDestroyed) showLibrary(loaded) }
        }
    }

    private fun showLibrary(loaded: List<AlbumFolder>) {
        folders = loaded
        if (loaded.first().items.isEmpty()) {
            showEmpty("手机里还没有照片和视频", canAllow = false)
            return
        }
        binding.emptyGroup.visibility = View.GONE
        binding.grid.visibility = View.VISIBLE
        showFolder(loaded.firstOrNull { it.name == folderName } ?: loaded.first())
    }

    private fun showFolder(folder: AlbumFolder) {
        folderName = folder.name
        binding.tvFolder.text = folder.name
        // Keeping an unchanged list lets the TV continue through the one it already knows.
        if (folder.items == shown) return
        shown = if (folder.items == AlbumSession.items) AlbumSession.items else folder.items
        adapter.notifyDataSetChanged()
    }

    private fun showEmpty(text: String, canAllow: Boolean) {
        shown = emptyList()
        adapter.notifyDataSetChanged()
        binding.grid.visibility = View.GONE
        binding.emptyGroup.visibility = View.VISIBLE
        binding.tvEmpty.text = text
        binding.btnAllow.visibility = if (canAllow) View.VISIBLE else View.GONE
    }

    private fun chooseFolder() {
        val dialog = BottomSheetDialog(this)
        val sheet = SheetFoldersBinding.inflate(layoutInflater)
        sheet.btnClose.setOnClickListener { dialog.dismiss() }
        for (folder in folders) {
            val row = ItemFolderBinding.inflate(layoutInflater, sheet.folderList, true)
            row.tvName.text = folder.name
            row.tvCount.text = folder.items.size.toString()
            row.ivSelected.visibility = if (folder.name == folderName) View.VISIBLE else View.GONE
            folder.items.firstOrNull()?.let { MediaImages.showThumbnail(row.ivCover, it) }
            row.root.setOnClickListener {
                showFolder(folder)
                binding.grid.scrollToPosition(0)
                dialog.dismiss()
            }
        }
        dialog.setContentView(sheet.root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    private fun cast(position: Int) {
        if (!wsClient.isConnected) {
            toast("还没连接电视")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !AlbumSession.isActive &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        AlbumSession.start(this, shown, position)
    }

    override fun onAlbumError(message: String) = toast(message)

    override fun onAlbumChanged() {
        val item = AlbumSession.current
        markCurrent(item)
        binding.panel.visibility = if (item != null) View.VISIBLE else View.GONE
        binding.btnStop.visibility = if (item != null) View.VISIBLE else View.GONE
        if (item == null) return

        binding.tvCurrentName.text = item.name.ifEmpty { if (item.isVideo) "视频" else "照片" }
        binding.tvCurrentPlace.text = "第 ${AlbumSession.index + 1} 个，共 ${AlbumSession.items.size} 个"
        setEnabled(binding.btnPrevious, AlbumSession.hasPrevious)
        setEnabled(binding.btnNext, AlbumSession.hasNext)

        val videoOnly = if (item.isVideo) View.VISIBLE else View.GONE
        binding.seekGroup.visibility = videoOnly
        binding.btnRewind.visibility = videoOnly
        binding.btnPause.visibility = videoOnly
        binding.btnForward.visibility = videoOnly
        binding.btnAuto.visibility = if (item.isVideo) View.GONE else View.VISIBLE
        val auto = AlbumSession.autoAdvance
        binding.btnAuto.setBackgroundResource(if (auto) R.drawable.bg_primary else R.drawable.bg_key_strong)
        binding.btnAuto.setTextColor(getColor(if (auto) R.color.on_accent else R.color.text))
        binding.btnAuto.contentDescription = if (auto) "自动翻页，已打开" else "自动翻页，已关闭"
        if (item.isVideo) showPlayback(AlbumSession.playback)
    }

    private fun showPlayback(playback: AlbumSession.Playback) {
        binding.btnPause.setImageResource(if (playback.paused) R.drawable.ic_play else R.drawable.ic_pause)
        binding.btnPause.contentDescription = if (playback.paused) "播放" else "暂停"
        binding.tvDuration.text = time(playback.durationMs)
        if (seeking) return
        binding.seekBar.max = playback.durationMs.toInt().coerceAtLeast(1)
        binding.seekBar.progress = playback.positionMs.toInt()
        binding.tvPosition.text = time(playback.positionMs)
    }

    /** Moves the frame in the grid to the item on the TV. */
    private fun markCurrent(item: AlbumItem?) {
        if (item?.uri == markedUri) return
        val before = shown.indexOfFirst { it.uri == markedUri }
        markedUri = item?.uri
        if (before >= 0) adapter.notifyItemChanged(before)
        if (item == null) return
        MediaImages.showThumbnail(binding.ivCurrent, item)
        val now = shown.indexOfFirst { it.uri == item.uri }
        if (now >= 0) adapter.notifyItemChanged(now)
    }

    private fun setEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.35f
    }

    private fun time(millis: Long): String = DateUtils.formatElapsedTime(millis / 1000).removePrefix("0")

    private inner class AlbumAdapter : RecyclerView.Adapter<AlbumHolder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlbumHolder {
            val holder = AlbumHolder(ItemAlbumBinding.inflate(layoutInflater, parent, false))
            holder.itemView.setOnClickListener {
                val position = holder.bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) cast(position)
            }
            return holder
        }

        override fun onBindViewHolder(holder: AlbumHolder, position: Int) {
            val item = shown[position]
            val selected = item.uri == markedUri
            MediaImages.showThumbnail(holder.binding.ivPhoto, item)
            holder.binding.tvDuration.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            holder.binding.tvDuration.text = item.duration
            holder.binding.selection.visibility = if (selected) View.VISIBLE else View.GONE
            holder.itemView.contentDescription =
                (if (item.isVideo) "视频，${item.duration}" else "照片") + if (selected) "，正在电视上显示" else ""
        }
    }

    private class AlbumHolder(val binding: ItemAlbumBinding) : RecyclerView.ViewHolder(binding.root)
}
