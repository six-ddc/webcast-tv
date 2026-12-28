package com.webcast.app.phone

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** Base for phone screens: receives TV updates while visible. */
abstract class RemoteActivity : AppCompatActivity(), RemoteSessionManager.UiObserver {

    protected val wsClient get() = RemoteSessionManager.wsClient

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
