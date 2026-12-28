package com.webcast.app.phone

import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.webcast.app.core.padForSystemBars

/** Base for phone screens: receives TV updates while visible. */
abstract class RemoteActivity : AppCompatActivity(), RemoteSessionManager.UiObserver {

    protected val wsClient get() = RemoteSessionManager.wsClient

    /** Shows [content] edge to edge, keeping its own padding clear of system bars and the keyboard. */
    protected fun showContent(content: View) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(content)
        content.padForSystemBars()
    }

    override fun onStart() {
        super.onStart()
        RemoteSessionManager.ensureInitialized(this)
        RemoteSessionManager.attachObserver(this)
    }

    override fun onStop() {
        RemoteSessionManager.detachObserver(this)
        super.onStop()
    }

    override fun onNotice(message: String) = toast(message)

    protected fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
