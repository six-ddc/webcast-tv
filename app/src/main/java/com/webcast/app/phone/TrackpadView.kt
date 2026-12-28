package com.webcast.app.phone

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Trackpad that follows only the first finger: slide to move the pointer, tap to click,
 * hold and slide to drag. Distances are reported in dp.
 */
class TrackpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onMove(dx: Float, dy: Float)
        fun onClick()
        fun onDragStart()
        fun onDragEnd()
    }

    private companion object {
        const val LONG_PRESS_MS = 400L
    }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var dragging = false

    private val startDrag = Runnable {
        dragging = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener?.onDragStart()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                moved = false
                dragging = false
                postDelayed(startDrag, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0) move(event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointerId) finish(click = !moved)
            }
            MotionEvent.ACTION_UP -> finish(click = !moved)
            MotionEvent.ACTION_CANCEL -> finish(click = false)
        }
        return true
    }

    private fun move(x: Float, y: Float) {
        if (!moved && !dragging) {
            // Small jitter must neither move the pointer nor cancel a long press.
            if (hypot(x - downX, y - downY) <= touchSlop) return
            moved = true
            removeCallbacks(startDrag)
            lastX = x
            lastY = y
            return
        }
        val dx = (x - lastX) / density
        val dy = (y - lastY) / density
        lastX = x
        lastY = y
        val gain = (1.8f + hypot(dx, dy) / 6f).coerceAtMost(4.5f)
        listener?.onMove(dx * gain, dy * gain)
    }

    private fun finish(click: Boolean) {
        if (pointerId == MotionEvent.INVALID_POINTER_ID) return
        pointerId = MotionEvent.INVALID_POINTER_ID
        removeCallbacks(startDrag)
        if (dragging) {
            dragging = false
            listener?.onDragEnd()
        } else if (click) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            listener?.onClick()
        }
    }
}
