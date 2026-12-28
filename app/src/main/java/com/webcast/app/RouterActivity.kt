package com.webcast.app

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.webcast.app.core.AppConfig
import com.webcast.app.phone.PhoneRemoteActivity
import com.webcast.app.tv.TvReceiverActivity

/**
 * Single entry point: opens the TV receiver or the phone remote, depending on the device and any
 * manual choice. Shared links and files always go to the phone remote.
 */
class RouterActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isShare = intent?.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW)
        val forward = if (isShare) {
            // Keeps the shared content and passes on permission to read it.
            Intent(intent).apply {
                setClass(this@RouterActivity, PhoneRemoteActivity::class.java)
                flags = this@RouterActivity.intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
        } else {
            val target = when (AppConfig.resolveAppMode(this)) {
                AppConfig.AppMode.TV -> TvReceiverActivity::class.java
                AppConfig.AppMode.PHONE -> PhoneRemoteActivity::class.java
            }
            Intent(this, target)
        }
        startActivity(forward)
        finish()
    }
}
