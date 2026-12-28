package com.webcast.app.phone

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import com.webcast.app.R
import com.webcast.app.databinding.ActivityTrackpadBinding

/** One-finger trackpad, scroll strip and keys, for use while looking at the TV. */
class TrackpadActivity : RemoteActivity() {

    private lateinit var binding: ActivityTrackpadBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTrackpadBinding.inflate(layoutInflater)
        showContent(binding.root)

        binding.btnUp.setOnClickListener { finish() }
        binding.trackpadView.listener = object : TrackpadView.Listener {
            override fun onMove(dx: Float, dy: Float) { wsClient.moveCursor(dx, dy) }
            override fun onClick() { wsClient.clickCursor() }
            override fun onDragStart() { wsClient.startDrag() }
            override fun onDragEnd() { wsClient.endDrag() }
        }
        binding.scrollStrip.onScroll = { dy -> wsClient.scroll(0f, dy) }

        press(binding.btnMouseLeft) { wsClient.clickCursor() }
        press(binding.btnMouseRight) { wsClient.rightClickCursor() }
        press(binding.btnKeyLeft) { wsClient.sendKey("ArrowLeft") }
        press(binding.btnKeyUp) { wsClient.sendKey("ArrowUp") }
        press(binding.btnKeyDown) { wsClient.sendKey("ArrowDown") }
        press(binding.btnKeyRight) { wsClient.sendKey("ArrowRight") }
        press(binding.btnKeySpace) { wsClient.sendKey("Space") }
        press(binding.btnKeyBackspace) { wsClient.sendKey("Backspace") }
        press(binding.btnKeyEsc) { wsClient.sendKey("Escape") }

        binding.btnSendText.setOnClickListener { sendText() }
        binding.etRemoteText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendText()
                true
            } else {
                false
            }
        }
    }

    override fun onConnectionChanged(connected: Boolean, label: Int) {
        if (!connected) toast(R.string.disconnected)
    }

    private fun press(view: View, action: () -> Unit) {
        view.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            action()
        }
    }

    private fun sendText() {
        val text = binding.etRemoteText.text.toString()
        if (text.isEmpty()) {
            wsClient.sendKey("Enter")
        } else {
            wsClient.inputText(text, submit = true)
            binding.etRemoteText.setText("")
        }
    }
}
