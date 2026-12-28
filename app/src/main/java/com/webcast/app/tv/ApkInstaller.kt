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
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Installs an APK from [store]. The system asks the person at the TV to confirm. */
class ApkInstaller(
    private val activity: AppCompatActivity,
    private val store: FileStore,
    private val onStatus: (message: String) -> Unit,
    private val onFilesChanged: () -> Unit
) {
    companion object {
        private const val TAG = "ApkInstaller"
        private const val ACTION_STATUS = "com.webcast.app.INSTALL_STATUS"
        private const val EXTRA_NAME = "apk_name"
    }

    private val packageInstaller = activity.packageManager.packageInstaller
    private val copying = AtomicBoolean(false)

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = handleStatus(intent)
    }

    init {
        ContextCompat.registerReceiver(
            activity, statusReceiver, IntentFilter(ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        thread(name = "ApkCleanup") {
            abandonOldSessions()
            deleteInstalledUpdates()
        }
    }

    fun release() {
        activity.unregisterReceiver(statusReceiver)
    }

    /** Runs on an HTTP thread. Throws [UserError] if the install cannot start. */
    fun install(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            activity.runOnUiThread { openPermissionSettings() }
            throw UserError("先在电视上允许 WebCast TV 安装应用，再点一次“安装”")
        }
        if (!copying.compareAndSet(false, true)) throw UserError("电视正在准备另一个安装")

        var sessionId = -1
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(file.length())
            sessionId = packageInstaller.createSession(params)
            packageInstaller.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 64 * 1024) }
                    session.fsync(out)
                }
                session.commit(statusIntent(sessionId, file.name).intentSender)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot install ${file.name}", e)
            abandon(sessionId)
            throw UserError("电视无法开始安装，请检查剩余空间")
        } finally {
            copying.set(false)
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
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            try {
                activity.startActivity(confirm ?: throw ActivityNotFoundException())
                onStatus("请用电视遥控器确认安装")
            } catch (e: Exception) {
                Log.e(TAG, "Cannot show the install screen", e)
                abandon(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
                onStatus("电视打不开安装界面")
            }
            return
        }
        Log.i(TAG, "$name: $status $detail")
        if (status == PackageInstaller.STATUS_SUCCESS) {
            store.delete(name)
            onFilesChanged()
        }
        onStatus(
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> "已安装 $name"
                PackageInstaller.STATUS_FAILURE_ABORTED -> "电视上取消了安装"
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "电视系统不允许安装这个应用"
                PackageInstaller.STATUS_FAILURE_CONFLICT -> "和电视上已有的版本冲突，先卸载旧版再安装"
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "这个应用不支持这台电视"
                PackageInstaller.STATUS_FAILURE_INVALID -> "安装包已损坏，请重新传一次"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "电视空间不够，先删掉一些文件"
                else -> "安装失败：${detail ?: "未知原因"}"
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

    /** Updating this app kills it before the success message arrives, so its APK is removed here. */
    private fun deleteInstalledUpdates() {
        try {
            val manager = activity.packageManager
            val installed = PackageInfoCompat.getLongVersionCode(manager.getPackageInfo(activity.packageName, 0))
            for (file in store.list().filter { kindOf(it.name) == Kind.APK }) {
                val info = manager.getPackageArchiveInfo(file.path, 0) ?: continue
                if (info.packageName == activity.packageName &&
                    PackageInfoCompat.getLongVersionCode(info) == installed
                ) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot clean up old updates", e)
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
