package com.webcast.app

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.webcast.app.core.AppConfig
import com.webcast.app.phone.PhoneRemoteActivity
import com.webcast.app.tv.TvReceiverActivity

/**
 * Single entry point for the unified APK.
 * - If launched via Android Share Sheet (ACTION_SEND), always routes to Phone Remote Mode.
 * - Otherwise auto-detects Sony Android TV vs Android Phone (with manual override support).
 */
class RouterActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isShareIntent = intent?.action == Intent.ACTION_SEND && intent.type == "text/plain"
        val targetClass = if (isShareIntent) {
            PhoneRemoteActivity::class.java
        } else {
            when (AppConfig.resolveAppMode(this)) {
                AppConfig.AppMode.TV -> TvReceiverActivity::class.java
                AppConfig.AppMode.PHONE -> PhoneRemoteActivity::class.java
            }
        }

        val forward = Intent(this, targetClass).apply {
            if (isShareIntent) {
                action = intent.action
                type = intent.type
                putExtra(Intent.EXTRA_TEXT, intent.getStringExtra(Intent.EXTRA_TEXT))
            }
        }
        startActivity(forward)
        finish()
    }
}
