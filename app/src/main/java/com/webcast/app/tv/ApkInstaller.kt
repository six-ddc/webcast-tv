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
import com.webcast.app.core.AppMessage
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Installs an APK from [store] or straight from a phone. The system asks the person at the TV to confirm. */
class ApkInstaller(
    private val activity: AppCompatActivity,
    private val store: FileStore,
    private val onStatus: (message: AppMessage, argument: String) -> Unit,
    private val onFilesChanged: () -> Unit
) {
    companion object {
        private const val TAG = "ApkInstaller"
        private const val ACTION_STATUS = "com.webcast.app.INSTALL_STATUS"
        private const val EXTRA_NAME = "apk_name"
        private const val EXTRA_SAVED = "apk_saved"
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

    /** Throws [UserError] if this app may not install others yet, and opens the setting for it. */
    fun checkPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            activity.runOnUiThread { openPermissionSettings() }
            throw UserError(AppMessage.INSTALL_PERMISSION)
        }
    }

    /** Runs on an HTTP thread. Throws [UserError] if the install cannot start. */
    fun install(file: File) = file.inputStream().use { install(file.name, file.length(), it, isSaved = true) }

    /** Installs straight from the network. The APK is never stored in [store]. */
    fun install(name: String, size: Long, input: InputStream) {
        if (size <= 0) throw UserError(AppMessage.FILE_EMPTY)
        store.checkBytes(size)
        install(name, size, input, isSaved = false)
    }

    private fun install(name: String, size: Long, input: InputStream, isSaved: Boolean) {
        checkPermission()
        if (!copying.compareAndSet(false, true)) throw UserError(AppMessage.INSTALL_BUSY)

        var sessionId = -1
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(size)
            sessionId = packageInstaller.createSession(params)
            packageInstaller.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, size).use { out ->
                    copyExactly(input, out, size)
                    session.fsync(out)
                }
                session.commit(statusIntent(sessionId, name, isSaved).intentSender)
            }
        } catch (e: UserError) {
            abandon(sessionId)
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Cannot install $name", e)
            abandon(sessionId)
            throw UserError(AppMessage.INSTALL_NOT_STARTED)
        } finally {
            copying.set(false)
        }
    }

    private fun copyExactly(input: InputStream, out: OutputStream, size: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) throw UserError(AppMessage.INTERRUPTED)
            out.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun statusIntent(sessionId: Int, name: String, isSaved: Boolean): PendingIntent {
        val intent = Intent(ACTION_STATUS).setPackage(activity.packageName)
            .putExtra(EXTRA_NAME, name)
            .putExtra(EXTRA_SAVED, isSaved)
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
                onStatus(AppMessage.INSTALL_CONFIRM, "")
            } catch (e: Exception) {
                Log.e(TAG, "Cannot show the install screen", e)
                abandon(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
                onStatus(AppMessage.INSTALL_NO_SCREEN, "")
            }
            return
        }
        Log.i(TAG, "$name: $status $detail")
        if (status == PackageInstaller.STATUS_SUCCESS && intent.getBooleanExtra(EXTRA_SAVED, false)) {
            store.delete(name)
            onFilesChanged()
        }
        val message = when (status) {
            PackageInstaller.STATUS_SUCCESS -> AppMessage.INSTALLED
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppMessage.INSTALL_CANCELED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> AppMessage.INSTALL_BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> AppMessage.INSTALL_CONFLICT
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> AppMessage.INSTALL_INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_INVALID -> AppMessage.INSTALL_INVALID
            PackageInstaller.STATUS_FAILURE_STORAGE -> AppMessage.INSTALL_NO_SPACE
            else -> AppMessage.INSTALL_FAILED
        }
        onStatus(message, if (message == AppMessage.INSTALLED) name else detail ?: status.toString())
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
