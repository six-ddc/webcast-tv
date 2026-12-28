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
        showContent(binding.root)
        onBackPressedDispatcher.addCallback(this, backFromSpaceHelp)

        binding.btnUp.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.btnSendFile.setOnClickListener {
            // File managers often mislabel APKs, so every type stays selectable.
            if (wsClient.isConnected) picker.launch(arrayOf("*/*")) else toast(R.string.no_tv)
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

    override fun onConnectionChanged(connected: Boolean, label: Int) {
        if (connected) refresh() else showMessage(getString(R.string.no_tv))
    }

    override fun onFilesChanged() = refresh()

    override fun onUploadProgress(progress: FileUploader.Progress?) {
        binding.uploadGroup.visibility = if (progress != null) View.VISIBLE else View.GONE
        if (progress == null) return
        val status = if (progress.bytesPerSecond > 0) {
            getString(R.string.upload_progress, progress.percent, size(progress.bytesPerSecond))
        } else {
            getString(R.string.upload_preparing)
        }
        binding.tvUploadName.text = progress.name
        binding.tvUploadDetail.text = if (progress.waiting > 0) {
            val waiting = resources.getQuantityString(R.plurals.files_waiting, progress.waiting, progress.waiting)
            getString(R.string.upload_waiting, status, waiting)
        } else {
            status
        }
        binding.uploadProgress.progress = progress.percent
    }

    override fun onUploadFailed(item: FileUploader.Item, error: TvError) {
        if (error.missingBytes <= 0) {
            toast(getString(R.string.file_error, item.name, textOf(error)))
            return
        }
        blockedItem = item
        missingBytes = error.missingBytes
        selected.clear()
        showSpaceHelp()
        refresh()
    }

    override fun onSentFileOpened(name: String, error: TvError?) {
        toast(
            if (error == null) getString(R.string.opened_on_tv)
            else getString(R.string.file_error, name, textOf(error))
        )
    }

    private fun refresh() {
        TvApi.list { result ->
            if (isDestroyed) return@list
            result.onSuccess {
                storage = it
                selected.retainAll(it.files.map { file -> file.name }.toSet())
                show(it)
            }.onFailure { showMessage(textOf(it)) }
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
        binding.tvTotal.text = getString(R.string.space_total, size(value.total))
        binding.tvShared.text = if (value.files.isEmpty()) {
            getString(R.string.no_files_sent)
        } else {
            getString(R.string.space_shared, size(value.shared))
        }
        val total = value.total.coerceAtLeast(1L).toFloat()
        val shared = value.shared / total
        val free = value.free / total
        setWeight(binding.barShared, shared)
        setWeight(binding.barFree, free)
        setWeight(binding.barOther, (1f - shared - free).coerceAtLeast(0f))
        binding.barShared.setBackgroundResource(if (blockedItem != null) R.color.danger else R.color.accent)

        binding.tvEmpty.setText(R.string.files_empty)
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
        row.tvDetail.text = getString(R.string.file_detail, size(file.size), Dates.relative(this, file.modifiedAt))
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
            row.checkBox.contentDescription = getString(R.string.select_file, file.name)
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
            "apk" -> R.string.install
            "web" -> R.string.open
            "image" -> R.string.view
            "video" -> R.string.play
            else -> null
        }
        action?.let { row.btnAction.setText(it) }
        row.btnAction.visibility = if (action != null) View.VISIBLE else View.GONE
        row.btnAction.setOnClickListener { if (file.kind == "apk") install(file) else open(file) }
        row.btnMore.setOnClickListener { anchor ->
            PopupMenu(this, anchor).apply {
                menu.add(R.string.delete)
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
                toast(R.string.opened_on_tv)
            }.onFailure { toast(textOf(it)) }
        }
    }

    private fun install(file: TvFile) {
        toast(R.string.install_preparing)
        TvApi.install(file.name) { result -> result.onFailure { toast(textOf(it)) } }
    }

    private fun confirmDelete(file: TvFile) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_file_title, file.name))
            .setMessage(R.string.delete_file_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                TvApi.delete(listOf(file.name)) { result -> result.onFailure { toast(textOf(it)) } }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSpaceHelp() {
        val item = blockedItem ?: return
        backFromSpaceHelp.isEnabled = true
        binding.shortGroup.visibility = View.VISIBLE
        binding.shortActions.visibility = View.VISIBLE
        binding.btnSendFile.visibility = View.GONE
        binding.tvShortTitle.text = getString(R.string.space_short_title, size(missingBytes))
        val isApk = item.name.endsWith(".apk", ignoreCase = true)
        val problem = getString(
            if (isApk) R.string.space_short_apk else R.string.space_short_file, item.name, size(item.size)
        )
        val advice = getString(
            if (storage?.files?.isEmpty() == true) R.string.space_short_no_files else R.string.space_short_advice
        )
        binding.tvShortDetail.text = getString(R.string.space_short_join, problem, advice)
        showFreeButton()
    }

    private fun showFreeButton() {
        val freed = storage?.files.orEmpty().filter { it.name in selected }.sumOf { it.size }
        val enough = freed >= missingBytes
        binding.btnFreeSpace.isEnabled = enough
        binding.btnFreeSpace.alpha = if (enough) 1f else 0.45f
        binding.btnFreeSpace.text = when {
            enough -> resources.getQuantityString(R.plurals.delete_and_send, selected.size, selected.size)
            freed > 0 -> getString(R.string.space_still_short, size(missingBytes - freed))
            else -> getString(R.string.select_files_to_delete)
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
                toast(textOf(it))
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
