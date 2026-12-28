package com.webcast.app.phone

import android.view.View
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.webcast.app.core.AppMessage
import com.webcast.app.core.padForSystemBars
import org.json.JSONObject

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

    override fun onNotice(notice: JSONObject) = toast(AppMessage.read(this, notice, "message"))

    protected fun textOf(error: Throwable): String = TvApi.readable(error).text(this)

    protected fun toast(@StringRes message: Int) = toast(getString(message))

    protected fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
