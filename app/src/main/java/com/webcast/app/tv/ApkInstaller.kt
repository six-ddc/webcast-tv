package com.webcast.app.tv

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams an uploaded APK straight into a system install session. The system then asks the person
 * at the TV to confirm. [prepare] and [receive] run on HTTP threads and return an error or null.
 */
class ApkInstaller(
    private val activity: AppCompatActivity,
    private val onStatus: (message: String) -> Unit
) {
    companion object {
        private const val TAG = "ApkInstaller"
        private const val ACTION_STATUS = "com.webcast.app.INSTALL_STATUS"
        private const val EXTRA_NAME = "apk_name"
        private const val SPACE_MARGIN_BYTES = 50L * 1024 * 1024
    }

    private val packageInstaller = activity.packageManager.packageInstaller
    private val receiving = AtomicBoolean(false)

    @Volatile
    private var inForeground = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = handleStatus(intent)
    }

    init {
        abandonOldSessions()
        ContextCompat.registerReceiver(
            activity, statusReceiver, IntentFilter(ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun onStart() {
        inForeground = true
    }

    fun onStop() {
        inForeground = false
    }

    fun release() {
        activity.unregisterReceiver(statusReceiver)
    }

    /** Checks permission before the upload, because granting it may restart this app. */
    fun prepare(): String? {
        if (!inForeground) return "请先在电视上打开 WebCast TV"
        if (receiving.get()) return "电视正在接收另一个安装包"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            activity.runOnUiThread { openPermissionSettings() }
            return "请在电视上允许 WebCast TV 安装未知应用，然后重新发送"
        }
        return null
    }

    fun receive(name: String, length: Long, input: InputStream): String? {
        prepare()?.let { return it }
        if (length <= 0) return "安装包是空的"
        if (activity.filesDir.usableSpace < length + SPACE_MARGIN_BYTES) return "电视存储空间不足"
        if (!receiving.compareAndSet(false, true)) return "电视正在接收另一个安装包"

        var sessionId = -1
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(length)
            sessionId = packageInstaller.createSession(params)
            packageInstaller.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, length).use { out ->
                    copyExactly(input, out, length)
                    session.fsync(out)
                }
                session.commit(statusIntent(sessionId, name).intentSender)
            }
            return null
        } catch (e: Exception) {
            Log.e(TAG, "Cannot receive $name", e)
            abandon(sessionId)
            return if (e is IOException) "传输中断，请重试" else "电视无法创建安装任务"
        } finally {
            receiving.set(false)
        }
    }

    private fun copyExactly(input: InputStream, out: java.io.OutputStream, length: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) throw IOException("Upload ended early")
            out.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun statusIntent(sessionId: Int, name: String): PendingIntent {
        val intent = Intent(ACTION_STATUS).setPackage(activity.packageName).putExtra(EXTRA_NAME, name)
        // The system adds the result to this intent, so it has to be mutable.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(
            activity, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable
        )
    }

    private fun handleStatus(intent: Intent) {
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            try {
                activity.startActivity(confirm ?: throw ActivityNotFoundException())
                onStatus("请用电视遥控器确认安装 $name")
            } catch (e: Exception) {
                Log.e(TAG, "Cannot show the install screen", e)
                abandon(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
                onStatus("电视无法打开安装界面")
            }
            return
        }
        Log.i(TAG, "$name: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        onStatus(
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> "$name 安装成功"
                PackageInstaller.STATUS_FAILURE_ABORTED -> "已在电视上取消安装"
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "电视系统阻止了安装"
                PackageInstaller.STATUS_FAILURE_CONFLICT -> "和已安装的版本冲突，可能是签名不同，请先卸载旧版"
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "这个应用不兼容这台电视"
                PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效或已损坏"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "电视存储空间不足"
                else -> "安装失败：${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "未知原因"}"
            }
        )
    }

    private fun openPermissionSettings() {
        val intents = mutableListOf(Intent(Settings.ACTION_SECURITY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val uri = Uri.parse("package:${activity.packageName}")
            intents.add(0, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri))
        }
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open ${intent.action}", e)
            }
        }
    }

    private fun abandonOldSessions() {
        try {
            packageInstaller.mySessions.forEach { abandon(it.sessionId) }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot list old sessions", e)
        }
    }

    private fun abandon(sessionId: Int) {
        if (sessionId < 0) return
        try { packageInstaller.abandonSession(sessionId) } catch (_: Exception) {}
    }
}
