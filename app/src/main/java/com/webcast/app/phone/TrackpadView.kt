package com.webcast.app.phone

import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Laptop-grade virtual touchpad:
 * - 1-finger slide: move virtual cursor with smooth acceleration
 * - 1-finger tap: left click
 * - 2-finger tap: right click (context menu)
 * - 1-finger long-press + slide: drag & drop
 * - 2-finger slide: smooth scroll
 */
class TrackpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onMove(dx: Float, dy: Float)
        fun onLeftClick()
        fun onRightClick()
        fun onDragStart()
        fun onDragEnd()
        fun onScroll(dx: Float, dy: Float)
    }

    var listener: Listener? = null

    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var twoDownX = 0f
    private var twoDownY = 0f
    private var downTime = 0L
    private var twoDownTime = 0L
    private var moved = false
    private var twoFingerMoved = false
    private var isTwoFinger = false
    private var isDragging = false

    private val longPressRunnable = Runnable {
        if (!moved && !isTwoFinger) {
            isDragging = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener?.onDragStart()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x; downY = event.y
                lastX = event.x; lastY = event.y
                downTime = event.eventTime
                moved = false
                twoFingerMoved = false
                isTwoFinger = false
                isDragging = false
                postDelayed(longPressRunnable, 420L)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPressRunnable)
                if (event.pointerCount == 2) {
                    isTwoFinger = true
                    twoFingerMoved = false
                    twoDownTime = event.eventTime
                    lastX = (event.getX(0) + event.getX(1)) / 2f
                    lastY = (event.getY(0) + event.getY(1)) / 2f
                    twoDownX = lastX
                    twoDownY = lastY
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    isTwoFinger = true
                    val cx = (event.getX(0) + event.getX(1)) / 2f
                    val cy = (event.getY(0) + event.getY(1)) / 2f
                    if (hypot((cx - twoDownX).toDouble(), (cy - twoDownY).toDouble()) > 16.0) {
                        twoFingerMoved = true
                    }
                    if (twoFingerMoved) {
                        listener?.onScroll((lastX - cx) * 2.5f, (lastY - cy) * 2.5f)
                    }
                    lastX = cx; lastY = cy
                } else if (!isTwoFinger) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > 12.0) {
                        moved = true
                        removeCallbacks(longPressRunnable)
                    }
                    val speed = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val gain = (1.6f + (speed / 24f)).coerceAtMost(3.8f)
                    listener?.onMove(dx * gain, dy * gain)
                    lastX = event.x; lastY = event.y
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                if (isDragging) {
                    listener?.onDragEnd()
                    isDragging = false
                } else if (isTwoFinger && !twoFingerMoved && (event.eventTime - twoDownTime) < 350L) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    listener?.onRightClick()
                } else if (!isTwoFinger && !moved && (event.eventTime - downTime) < 350L) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    listener?.onLeftClick()
                }
                isTwoFinger = false
                twoFingerMoved = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
