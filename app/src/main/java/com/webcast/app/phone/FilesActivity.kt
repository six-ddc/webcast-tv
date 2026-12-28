package com.webcast.app.phone

import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.webcast.app.R
import com.webcast.app.databinding.ActivityFilesBinding
import com.webcast.app.databinding.ItemFileBinding

/** Files on the TV: send, open, install and delete, with help when space runs out. */
class FilesActivity : RemoteActivity(), FileUploader.Listener {

    private lateinit var binding: ActivityFilesBinding
    private var storage: TvStorage? = null
    private var blockedItem: FileUploader.Item? = null
    private var missingBytes = 0L
    private val selected = mutableSetOf<String>()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) FileUploader.add(this, uris)
    }

    private val backFromSpaceHelp = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = leaveSpaceHelp()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        onBackPressedDispatcher.addCallback(this, backFromSpaceHelp)

        binding.btnUp.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.btnSendFile.setOnClickListener {
            // File managers often mislabel APKs, so every type stays selectable.
            if (wsClient.isConnected) picker.launch(arrayOf("*/*")) else toast("还没连接电视")
        }
        binding.btnCancelUpload.setOnClickListener { FileUploader.cancelCurrent() }
        binding.btnFreeSpace.setOnClickListener { deleteSelectedAndRetry() }
        binding.btnGiveUp.setOnClickListener { leaveSpaceHelp() }
    }

    override fun onStart() {
        super.onStart()
        FileUploader.listener = this
    }

    override fun onStop() {
        if (FileUploader.listener === this) FileUploader.listener = null
        super.onStop()
    }

    override fun onConnectionChanged(connected: Boolean, label: String) {
        if (connected) refresh() else showMessage("还没连接电视")
    }

    override fun onFilesChanged() = refresh()

    override fun onUploadProgress(progress: FileUploader.Progress?) {
        binding.uploadGroup.visibility = if (progress != null) View.VISIBLE else View.GONE
        if (progress == null) return
        val waiting = if (progress.waiting > 0) "，还有 ${progress.waiting} 个在排队" else ""
        binding.tvUploadName.text = progress.name
        binding.tvUploadDetail.text = if (progress.bytesPerSecond > 0) {
            "已传 ${progress.percent}%，每秒 ${size(progress.bytesPerSecond)}$waiting"
        } else {
            "准备传输$waiting"
        }
        binding.uploadProgress.progress = progress.percent
    }

    override fun onUploadFailed(item: FileUploader.Item, error: TvError) {
        if (error.missingBytes <= 0) {
            toast("${item.name}：${error.message}")
            return
        }
        blockedItem = item
        missingBytes = error.missingBytes
        selected.clear()
        showSpaceHelp()
        refresh()
    }

    override fun onSentFileOpened(name: String, error: TvError?) {
        toast(if (error == null) "已在电视上打开" else "${name}：${error.message}")
    }

    private fun refresh() {
        TvApi.list { result ->
            if (isDestroyed) return@list
            result.onSuccess {
                storage = it
                selected.retainAll(it.files.map { file -> file.name }.toSet())
                show(it)
            }.onFailure { showMessage(it.message.orEmpty()) }
        }
    }

    private fun showMessage(text: String) {
        binding.tvEmpty.text = text
        binding.tvEmpty.visibility = View.VISIBLE
        binding.spaceGroup.visibility = View.INVISIBLE
        binding.fileList.removeAllViews()
    }

    private fun show(value: TvStorage) {
        binding.spaceGroup.visibility = View.VISIBLE
        binding.tvFree.text = size(value.free)
        binding.tvTotal.text = "可用，共 ${size(value.total)}"
        binding.tvShared.text = if (value.files.isEmpty()) "还没传过文件" else "传来的文件占 ${size(value.shared)}"
        val total = value.total.coerceAtLeast(1L).toFloat()
        val shared = value.shared / total
        val free = value.free / total
        setWeight(binding.barShared, shared)
        setWeight(binding.barFree, free)
        setWeight(binding.barOther, (1f - shared - free).coerceAtLeast(0f))
        binding.barShared.setBackgroundResource(if (blockedItem != null) R.color.danger else R.color.accent)

        binding.tvEmpty.text = "点“传文件”，把安装包、网页、图片或视频发到电视。"
        binding.tvEmpty.visibility = if (value.files.isEmpty() && blockedItem == null) View.VISIBLE else View.GONE
        binding.fileList.removeAllViews()
        value.files.forEachIndexed { index, file ->
            if (index > 0) addDivider()
            addRow(file)
        }
        if (blockedItem != null) showSpaceHelp()
    }

    private fun addRow(file: TvFile) {
        val row = ItemFileBinding.inflate(layoutInflater, binding.fileList, true)
        row.tvName.text = file.name
        row.tvDetail.text = "${size(file.size)}，${Dates.relative(file.modifiedAt)}"
        row.ivKind.setImageResource(
            when (file.kind) {
                "apk" -> R.drawable.ic_app
                "web" -> R.drawable.ic_web
                "image" -> R.drawable.ic_img
                "video" -> R.drawable.ic_video
                else -> R.drawable.ic_file
            }
        )
        if (blockedItem != null) {
            row.checkBox.visibility = View.VISIBLE
            row.checkBox.isChecked = file.name in selected
            row.checkBox.contentDescription = "选中 ${file.name}"
            row.checkBox.setOnCheckedChangeListener { _, checked ->
                if (checked) selected.add(file.name) else selected.remove(file.name)
                showFreeButton()
            }
            row.root.setOnClickListener { row.checkBox.toggle() }
            row.ivKind.visibility = View.GONE
            row.btnAction.visibility = View.GONE
            row.btnMore.visibility = View.GONE
            return
        }
        val action = when (file.kind) {
            "apk" -> "安装"
            "web" -> "打开"
            "image" -> "查看"
            "video" -> "播放"
            else -> null
        }
        row.btnAction.text = action
        row.btnAction.visibility = if (action != null) View.VISIBLE else View.GONE
        row.btnAction.setOnClickListener { if (file.kind == "apk") install(file) else open(file) }
        row.btnMore.setOnClickListener { anchor ->
            PopupMenu(this, anchor).apply {
                menu.add("删除")
                setOnMenuItemClickListener {
                    confirmDelete(file)
                    true
                }
                show()
            }
        }
    }

    private fun addDivider() {
        val height = resources.displayMetrics.density.toInt().coerceAtLeast(1)
        val line = View(this).apply { setBackgroundResource(R.color.line) }
        binding.fileList.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height))
    }

    private fun open(file: TvFile) {
        TvApi.open(file.name) { result ->
            result.onSuccess {
                HistoryStore.get(this).add(HistoryStore.fileUrl(file.name), file.name)
                toast("已在电视上打开")
            }.onFailure { toast(it.message.orEmpty()) }
        }
    }

    private fun install(file: TvFile) {
        toast("正在准备安装")
        TvApi.install(file.name) { result -> result.onFailure { toast(it.message.orEmpty()) } }
    }

    private fun confirmDelete(file: TvFile) {
        MaterialAlertDialogBuilder(this)
            .setTitle("删除“${file.name}”？")
            .setMessage("会从电视上删除，手机里的原文件不受影响。")
            .setPositiveButton("删除") { _, _ ->
                TvApi.delete(listOf(file.name)) { result -> result.onFailure { toast(it.message.orEmpty()) } }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSpaceHelp() {
        val item = blockedItem ?: return
        backFromSpaceHelp.isEnabled = true
        binding.shortGroup.visibility = View.VISIBLE
        binding.shortActions.visibility = View.VISIBLE
        binding.btnSendFile.visibility = View.GONE
        binding.tvShortTitle.text = "空间不够，还差 ${size(missingBytes)}"
        val installNote = if (item.name.endsWith(".apk", ignoreCase = true)) "，安装时还要再占一份空间" else ""
        val advice = if (storage?.files?.isEmpty() == true) {
            "电视上没有传来的文件可删，请在电视设置里清理空间。"
        } else {
            "先删掉一些文件，就能接着传。"
        }
        binding.tvShortDetail.text = "“${item.name}”有 ${size(item.size)}$installNote。$advice"
        showFreeButton()
    }

    private fun showFreeButton() {
        val freed = storage?.files.orEmpty().filter { it.name in selected }.sumOf { it.size }
        val enough = freed >= missingBytes
        binding.btnFreeSpace.isEnabled = enough
        binding.btnFreeSpace.alpha = if (enough) 1f else 0.45f
        binding.btnFreeSpace.text = when {
            enough -> "删除 ${selected.size} 个并继续传"
            freed > 0 -> "还差 ${size(missingBytes - freed)}"
            else -> "选择要删除的文件"
        }
    }

    private fun deleteSelectedAndRetry() {
        val item = blockedItem ?: return
        binding.btnFreeSpace.isEnabled = false
        TvApi.delete(selected.toList()) { result ->
            result.onSuccess {
                leaveSpaceHelp()
                FileUploader.retry(this, item)
            }.onFailure {
                toast(it.message.orEmpty())
                refresh()
            }
        }
    }

    private fun leaveSpaceHelp() {
        blockedItem = null
        selected.clear()
        backFromSpaceHelp.isEnabled = false
        binding.shortGroup.visibility = View.GONE
        binding.shortActions.visibility = View.GONE
        binding.btnSendFile.visibility = View.VISIBLE
        refresh()
    }

    private fun setWeight(view: View, weight: Float) {
        view.layoutParams = (view.layoutParams as LinearLayout.LayoutParams).apply { this.weight = weight }
    }

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)
}
