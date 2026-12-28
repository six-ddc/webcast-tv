package com.webcast.app.tv

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import androidx.core.view.ViewConfigurationCompat
import org.json.JSONObject

class WebViewInputBridge(
    private val webView: WebView,
    private val cursorView: CursorOverlayView
) {
    private var isDragging = false
    private var dragDownTime = 0L

    /** [dx] and [dy] are in dp, so every remote moves the pointer at the same speed. */
    fun moveCursor(dx: Float, dy: Float) {
        val density = webView.resources.displayMetrics.density
        cursorView.moveBy(dx * density, dy * density)
        dispatchMove()
    }

    /** [x] and [y] are fractions (0..1) of the page. */
    fun moveCursorTo(x: Float, y: Float) {
        cursorView.moveTo(x.coerceIn(0f, 1f) * cursorView.width, y.coerceIn(0f, 1f) * cursorView.height)
        dispatchMove()
    }

    private fun dispatchMove() {
        val x = cursorView.cursorX
        val y = cursorView.cursorY
        val now = SystemClock.uptimeMillis()

        if (isDragging) {
            val moveEvent = MotionEvent.obtain(dragDownTime, now, MotionEvent.ACTION_MOVE, x, y, 0)
            webView.dispatchTouchEvent(moveEvent)
            moveEvent.recycle()
        } else {
            val hoverEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y, 0)
            hoverEvent.source = InputDevice.SOURCE_MOUSE
            webView.dispatchGenericMotionEvent(hoverEvent)
            hoverEvent.recycle()
        }
    }

    fun clickAtCursor() {
        val x = cursorView.cursorX
        val y = cursorView.cursorY
        cursorView.triggerClickRipple(isRightClick = false)

        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 45L, MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(down)
        webView.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    /**
     * Triggers a right-click (secondary mouse button + contextmenu event) at the
     * current virtual cursor coordinates so web apps (Figma, Notion, Sheets, etc.)
     * open their custom context menus.
     */
    fun rightClickAtCursor() {
        val density = webView.resources.displayMetrics.density
        val cssX = cursorView.cursorX / density
        val cssY = cursorView.cursorY / density
        cursorView.triggerClickRipple(isRightClick = true)

        val js = """
            (function() {
                var x = $cssX;
                var y = $cssY;
                var el = document.elementFromPoint(x, y) || document.body;
                if (!el) return;
                var common = {
                    bubbles: true,
                    cancelable: true,
                    view: window,
                    clientX: x,
                    clientY: y,
                    screenX: x,
                    screenY: y,
                    button: 2,
                    buttons: 2
                };
                el.dispatchEvent(new MouseEvent('mousedown', common));
                el.dispatchEvent(new MouseEvent('mouseup', Object.assign({}, common, { buttons: 0 })));
                el.dispatchEvent(new MouseEvent('contextmenu', Object.assign({}, common, { buttons: 0 })));
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun startDrag() {
        if (isDragging) return
        val x = cursorView.cursorX
        val y = cursorView.cursorY
        dragDownTime = SystemClock.uptimeMillis()
        isDragging = true
        cursorView.setDragging(true)
        val down = MotionEvent.obtain(dragDownTime, dragDownTime, MotionEvent.ACTION_DOWN, x, y, 0)
        webView.dispatchTouchEvent(down)
        down.recycle()
    }

    fun endDrag() {
        if (!isDragging) return
        val x = cursorView.cursorX
        val y = cursorView.cursorY
        val now = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(dragDownTime, now, MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(up)
        up.recycle()
        isDragging = false
        cursorView.setDragging(false)
    }

    /** Turns a real mouse wheel, which pages can also use to zoom. Distances are in dp. */
    fun turnWheel(dx: Float, dy: Float) {
        val density = webView.resources.displayMetrics.density
        val configuration = ViewConfiguration.get(webView.context)
        val vertical = ViewConfigurationCompat.getScaledVerticalScrollFactor(configuration, webView.context)
        val horizontal = ViewConfigurationCompat.getScaledHorizontalScrollFactor(configuration, webView.context)
        val now = SystemClock.uptimeMillis()
        val properties = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply {
            x = cursorView.cursorX
            y = cursorView.cursorY
            setAxisValue(MotionEvent.AXIS_VSCROLL, -dy * density / vertical)
            setAxisValue(MotionEvent.AXIS_HSCROLL, dx * density / horizontal)
        }
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(properties), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        webView.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    fun scroll(dx: Float, dy: Float) {
        cursorView.showScrolling()
        val x = cursorView.cursorX / webView.resources.displayMetrics.density
        val y = cursorView.cursorY / webView.resources.displayMetrics.density
        val js = """
            (function() {
                var dx = $dx;
                var dy = $dy;
                var el = document.elementFromPoint($x, $y);
                while (el && el !== document.body && el !== document.documentElement) {
                    var style = window.getComputedStyle(el);
                    var canY = (style.overflowY === 'auto' || style.overflowY === 'scroll') && el.scrollHeight > el.clientHeight;
                    var canX = (style.overflowX === 'auto' || style.overflowX === 'scroll') && el.scrollWidth > el.clientWidth;
                    if ((dy !== 0 && canY) || (dx !== 0 && canX)) {
                        el.scrollBy({ left: dx, top: dy, behavior: 'auto' });
                        return;
                    }
                    el = el.parentElement;
                }
                window.scrollBy({ left: dx, top: dy, behavior: 'auto' });
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    /** Types as a real keyboard would, so pages also receive key events. */
    fun typeText(text: String) {
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
        if (events == null) {
            // The virtual keyboard has no keys for these characters.
            injectText(text)
            return
        }
        if (!webView.hasFocus()) webView.requestFocus()
        events.forEach { webView.dispatchKeyEvent(it) }
    }

    fun injectText(text: String, submit: Boolean = false) {
        val escaped = JSONObject.quote(text)
        val submitFlag = if (submit) "true" else "false"
        val js = """
            (function() {
                var txt = $escaped;
                var el = document.activeElement;
                if (!el || el === document.body) {
                    el = document.querySelector('input:not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="button"]):not([type="submit"]), textarea, [contenteditable="true"]');
                    if (el) el.focus();
                }
                if (!el) return;

                if (el.isContentEditable) {
                    document.execCommand('insertText', false, txt);
                } else if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
                    var proto = el.tagName === 'TEXTAREA'
                        ? window.HTMLTextAreaElement.prototype
                        : window.HTMLInputElement.prototype;
                    var setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                    var start = typeof el.selectionStart === 'number' ? el.selectionStart : el.value.length;
                    var end = typeof el.selectionEnd === 'number' ? el.selectionEnd : el.value.length;
                    var nextVal = el.value.slice(0, start) + txt + el.value.slice(end);
                    if (setter) setter.call(el, nextVal); else el.value = nextVal;
                    if (typeof el.setSelectionRange === 'function') {
                        var pos = start + txt.length;
                        el.setSelectionRange(pos, pos);
                    }
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                }

                if ($submitFlag) {
                    var kd = new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true });
                    var ku = new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true });
                    el.dispatchEvent(kd);
                    el.dispatchEvent(ku);
                    if (el.form && typeof el.form.requestSubmit === 'function') {
                        el.form.requestSubmit();
                    }
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun sendKey(keyName: String) {
        val androidKeyCode = when (keyName.lowercase()) {
            "enter" -> KeyEvent.KEYCODE_ENTER
            "backspace" -> KeyEvent.KEYCODE_DEL
            "tab" -> KeyEvent.KEYCODE_TAB
            "escape", "esc" -> KeyEvent.KEYCODE_ESCAPE
            "space" -> KeyEvent.KEYCODE_SPACE
            "arrowup", "up" -> KeyEvent.KEYCODE_DPAD_UP
            "arrowdown", "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "arrowleft", "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "arrowright", "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "pageup" -> KeyEvent.KEYCODE_PAGE_UP
            "pagedown" -> KeyEvent.KEYCODE_PAGE_DOWN
            else -> null
        }

        // Native key events already reach the page as DOM events, so scripts are only for other keys.
        if (androidKeyCode != null) {
            if (!webView.hasFocus()) webView.requestFocus()
            val now = SystemClock.uptimeMillis()
            webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, androidKeyCode, 0))
            webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, androidKeyCode, 0))
            return
        }

        val qKey = JSONObject.quote(keyName)
        val js = """
            (function() {
                var target = document.activeElement || document.body;
                var opts = { key: $qKey, bubbles: true, cancelable: true };
                target.dispatchEvent(new KeyboardEvent('keydown', opts));
                target.dispatchEvent(new KeyboardEvent('keyup', opts));
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }
}
