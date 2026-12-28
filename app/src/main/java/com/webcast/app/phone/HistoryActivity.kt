package com.webcast.app.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.webcast.app.R
import com.webcast.app.databinding.ActivityHistoryBinding
import com.webcast.app.databinding.ItemFavoriteBinding
import com.webcast.app.databinding.ItemHistoryBinding

/** Pages and files opened before. Tap one to show it on the TV again. */
class HistoryActivity : RemoteActivity() {

    private lateinit var binding: ActivityHistoryBinding
    private lateinit var history: HistoryStore
    private val density get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        history = HistoryStore.get(this)
        binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnUp.setOnClickListener { finish() }
        binding.btnClear.setOnClickListener { confirmClear() }
        binding.etSearch.doAfterTextChanged { show() }
        show()
    }

    private fun show() {
        val query = binding.etSearch.text.toString().trim()
        val matches = history.entries.filter {
            query.isEmpty() || it.title.contains(query, true) || it.url.contains(query, true)
        }
        val favorites = matches.filter { it.favorite }
        val recent = matches.filter { !it.favorite }
        binding.btnClear.visibility = if (history.entries.any { !it.favorite }) View.VISIBLE else View.GONE
        binding.historyList.removeAllViews()

        if (matches.isEmpty()) {
            addText(
                if (query.isEmpty()) "投到电视的网页和文件会记在这里。" else "没有找到“$query”",
                R.style.Text_Body, 32
            )
            return
        }
        if (favorites.isNotEmpty()) {
            addText("常用", R.style.Text_Muted, 22)
            favorites.chunked(2).forEach { addFavorites(it) }
        }
        var day = ""
        for (entry in recent) {
            val entryDay = Dates.day(entry.openedAt)
            if (entryDay != day) {
                day = entryDay
                addText(day, R.style.Text_Muted, 22)
            } else {
                addDivider()
            }
            addRow(entry)
        }
    }

    private fun addText(text: String, style: Int, topMarginDp: Int) {
        val view = TextView(this, null, 0, style).apply { this.text = text }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.topMargin = (topMarginDp * density).toInt()
        binding.historyList.addView(view, params)
    }

    private fun addDivider() {
        val line = View(this).apply { setBackgroundResource(R.color.line) }
        binding.historyList.addView(
            line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, density.toInt().coerceAtLeast(1))
        )
    }

    private fun addFavorites(pair: List<HistoryStore.Entry>) {
        val row = LinearLayout(this)
        val gap = (10 * density).toInt()
        pair.forEachIndexed { index, entry ->
            val item = ItemFavoriteBinding.inflate(layoutInflater, row, true)
            if (index > 0) (item.root.layoutParams as LinearLayout.LayoutParams).marginStart = gap
            item.tvTitle.text = entry.title
            item.tvHost.text = entry.source
            item.root.setOnClickListener { open(entry) }
            item.root.setOnLongClickListener {
                showMenu(it, entry)
                true
            }
        }
        if (pair.size == 1) {
            val filler = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = gap }
            row.addView(View(this), filler)
        }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.topMargin = gap
        binding.historyList.addView(row, params)
    }

    private fun addRow(entry: HistoryStore.Entry) {
        val row = ItemHistoryBinding.inflate(layoutInflater, binding.historyList, true)
        row.tvTitle.text = entry.title
        row.tvHost.text = entry.source
        row.tvTime.text = Dates.time(entry.openedAt)
        row.rowBody.setOnClickListener { open(entry) }
        row.btnMore.setOnClickListener { showMenu(it, entry) }
    }

    private fun showMenu(anchor: View, entry: HistoryStore.Entry) {
        PopupMenu(this, anchor).apply {
            menu.add(if (entry.favorite) "从常用中移除" else "加入常用").setOnMenuItemClickListener {
                history.setFavorite(entry.url, entry.title, !entry.favorite)
                this@HistoryActivity.show()
                true
            }
            if (entry.fileName == null) {
                menu.add("复制网址").setOnMenuItemClickListener {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("网址", entry.url))
                    toast("已复制网址")
                    true
                }
            }
            menu.add("删除记录").setOnMenuItemClickListener {
                history.remove(entry.url)
                this@HistoryActivity.show()
                true
            }
            show()
        }
    }

    private fun open(entry: HistoryStore.Entry) {
        if (!wsClient.isConnected) {
            toast("还没连接电视")
            return
        }
        val file = entry.fileName
        if (file == null) {
            history.add(entry.url)
            wsClient.openUrl(entry.url)
            finish()
            return
        }
        TvApi.open(file) { result ->
            result.onSuccess {
                history.add(entry.url)
                finish()
            }.onFailure { toast(it.message.orEmpty()) }
        }
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle("清空打开记录？")
            .setMessage("常用里的网页会保留。")
            .setPositiveButton("清空") { _, _ ->
                history.clear()
                show()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
