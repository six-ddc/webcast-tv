package com.webcast.app.phone

import android.app.Activity
import android.content.Intent
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.webcast.app.core.AppConfig
import com.webcast.app.databinding.ItemDeviceBinding
import com.webcast.app.databinding.SheetDevicesBinding
import com.webcast.app.tv.TvReceiverActivity

/** Lets the person pick a TV, find more, or use this device as the TV. */
class DeviceSheet(private val activity: Activity) {

    companion object {
        fun askForIp(activity: Activity) {
            val input = EditText(activity).apply {
                hint = "192.168.1.20"
                inputType = InputType.TYPE_CLASS_PHONE
            }
            val margin = (24 * activity.resources.displayMetrics.density).toInt()
            val box = FrameLayout(activity).apply {
                setPadding(margin, margin / 3, margin, 0)
                addView(input)
            }
            MaterialAlertDialogBuilder(activity)
                .setTitle("输入电视的 IP 地址")
                .setMessage("电视等待页的左下角可以看到")
                .setView(box)
                .setPositiveButton("连接") { _, _ ->
                    val host = input.text.toString().trim().substringBefore(":")
                    if (host.isNotEmpty()) RemoteSessionManager.wsClient.connect(host)
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private val dialog = BottomSheetDialog(activity)
    private val binding = SheetDevicesBinding.inflate(activity.layoutInflater)
    private val refresh = object : Runnable {
        override fun run() {
            showDevices()
            binding.root.postDelayed(this, 1000L)
        }
    }

    fun show() {
        binding.btnClose.setOnClickListener { dialog.dismiss() }
        binding.btnRescan.setOnClickListener { RemoteSessionManager.rescan() }
        binding.btnManualIp.setOnClickListener {
            dialog.dismiss()
            askForIp(activity)
        }
        binding.btnBecomeTv.setOnClickListener {
            dialog.dismiss()
            confirmBecomeTv()
        }
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnDismissListener { binding.root.removeCallbacks(refresh) }
        RemoteSessionManager.rescan()
        refresh.run()
        dialog.show()
    }

    private fun showDevices() {
        val client = RemoteSessionManager.wsClient
        val devices = RemoteSessionManager.discoveredTvs.values.toList()
        binding.tvNoDevices.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
        binding.deviceList.removeAllViews()
        for (device in devices) {
            val row = ItemDeviceBinding.inflate(activity.layoutInflater, binding.deviceList, true)
            val selected = client.isConnected && client.currentEndpoint == device.endpoint
            row.tvName.text = device.name
            row.tvHost.text = device.host
            row.ivSelected.visibility = if (selected) View.VISIBLE else View.GONE
            row.root.setOnClickListener {
                client.connect(device.endpoint, device.name)
                dialog.dismiss()
            }
        }
    }

    private fun confirmBecomeTv() {
        MaterialAlertDialogBuilder(activity)
            .setTitle("把这台设备当电视用？")
            .setMessage("它会显示等待页，由另一台手机来控制。点“切回手机端”可以换回来。")
            .setPositiveButton("当电视用") { _, _ ->
                AppConfig.setModeOverride(activity, AppConfig.AppMode.TV)
                activity.startActivity(Intent(activity, TvReceiverActivity::class.java))
                activity.finish()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
