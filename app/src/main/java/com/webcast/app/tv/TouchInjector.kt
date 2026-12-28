package com.webcast.app.tv

import android.graphics.Point
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject

/**
 * Replays multi-touch gestures from a phone on [view]. Coordinates are fractions (0..1) of the screen.
 * One phone owns a gesture from its first finger down until its last finger up.
 */
class TouchInjector(
    private val view: View,
    private val screenSize: () -> Point
) {

    private class Pointer(val id: Int, val x: Float, val y: Float)

    private var owner: Any? = null
    private var downTime = 0L
    private var lastEventTime = 0L
    private var pointers: List<Pointer> = emptyList()

    fun handle(client: Any, cmd: JSONObject) {
        val next = parsePointers(cmd) ?: return
        val index = cmd.optInt("index", 0)
        val action = cmd.optString("action")

        if (action == "down") {
            if (owner != null && owner != client) return
            cancel()
            owner = client
            downTime = SystemClock.uptimeMillis()
            lastEventTime = downTime
            pointers = next
            view.requestFocus()
            dispatch(MotionEvent.ACTION_DOWN)
            return
        }

        if (owner != client) return
        if (action == "cancel") {
            cancel()
            return
        }
        val expected = pointers.map { it.id }
        val ids = next.map { it.id }
        val valid = when (action) {
            "pointer_down" -> index in ids.indices && ids.filterIndexed { i, _ -> i != index } == expected
            "pointer_up" -> index in ids.indices && ids.size > 1 && ids == expected
            else -> ids == expected
        }
        if (!valid) {
            cancel()
            return
        }

        // Phone timestamps keep fling velocity correct when the network delivers events in bursts.
        lastEventTime = (downTime + cmd.optLong("t", 0L))
            .coerceAtMost(SystemClock.uptimeMillis())
            .coerceAtLeast(lastEventTime)
        pointers = next
        val shiftedIndex = index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        when (action) {
            "move" -> dispatch(MotionEvent.ACTION_MOVE)
            "pointer_down" -> dispatch(MotionEvent.ACTION_POINTER_DOWN or shiftedIndex)
            "pointer_up" -> {
                dispatch(MotionEvent.ACTION_POINTER_UP or shiftedIndex)
                pointers = next.filterIndexed { i, _ -> i != index }
            }
            "up" -> {
                dispatch(MotionEvent.ACTION_UP)
                reset()
            }
        }
    }

    fun releaseClient(client: Any) {
        if (owner == client) cancel()
    }

    private fun cancel() {
        if (owner == null) return
        lastEventTime = SystemClock.uptimeMillis()
        dispatch(MotionEvent.ACTION_CANCEL)
        reset()
    }

    private fun reset() {
        owner = null
        pointers = emptyList()
    }

    private fun parsePointers(cmd: JSONObject): List<Pointer>? {
        val array = cmd.optJSONArray("pointers") ?: return null
        if (array.length() !in 1..10) return null
        return List(array.length()) { i ->
            val p = array.optJSONObject(i) ?: return null
            val x = p.optDouble("x")
            val y = p.optDouble("y")
            val id = p.optInt("id", -1)
            if (x.isNaN() || y.isNaN() || id !in 0..31) return null
            Pointer(id, x.toFloat().coerceIn(0f, 1f), y.toFloat().coerceIn(0f, 1f))
        }
    }

    private fun dispatch(action: Int) {
        val screen = screenSize()
        val origin = IntArray(2).also { view.getLocationOnScreen(it) }
        val properties = Array(pointers.size) { i ->
            MotionEvent.PointerProperties().apply {
                id = pointers[i].id
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(pointers.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = (pointers[i].x * screen.x - origin[0]).coerceIn(0f, view.width - 1f)
                y = (pointers[i].y * screen.y - origin[1]).coerceIn(0f, view.height - 1f)
                pressure = 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(
            downTime, lastEventTime, action, pointers.size, properties, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        view.dispatchTouchEvent(event)
        event.recycle()
    }
}
