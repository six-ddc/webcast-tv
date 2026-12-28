package com.webcast.app.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.core.content.ContextCompat
import com.webcast.app.R
import kotlin.math.abs

/** A scroll wheel that lies flat: slide to scroll the TV page, flick to keep it rolling. */
class ScrollStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Receives the scroll distance in dp. Positive moves further down the page. */
    var onScroll: ((dy: Float) -> Unit)? = null

    private companion object {
        const val GAIN = 1.6f
        const val TICK_DP = 22f
        const val LARGE_TICK_EVERY = 4
    }

    private val density = resources.displayMetrics.density
    private val tickGap = TICK_DP * density
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maxFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private val scroller = OverScroller(context)
    private var tracker: VelocityTracker? = null
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var lastY = 0f
    private var flingY = 0
    /** Total finger travel, which places the tick marks. */
    private var travel = 0f

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text)
        textSize = 13f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val label = context.getString(R.string.scroll)
    private val largeTick = ContextCompat.getColor(context, R.color.text_muted)
    private val smallTick = ContextCompat.getColor(context, R.color.storage_other)
    private val ground = ContextCompat.getColor(context, R.color.key)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                pointerId = event.getPointerId(0)
                lastY = event.y
                tracker = VelocityTracker.obtain().also { it.addMovement(event) }
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0) {
                    tracker?.addMovement(event)
                    val y = event.getY(index)
                    scrollBy(lastY - y)
                    lastY = y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointerId) release(fling = false)
            }
            MotionEvent.ACTION_UP -> release(fling = true)
            MotionEvent.ACTION_CANCEL -> release(fling = false)
        }
        return true
    }

    private fun release(fling: Boolean) {
        val current = tracker ?: return
        if (fling) {
            current.computeCurrentVelocity(1000, maxFling)
            val velocity = -current.getYVelocity(pointerId)
            if (abs(velocity) > minFling) {
                flingY = 0
                scroller.fling(0, 0, 0, velocity.toInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
                postInvalidateOnAnimation()
            }
        }
        current.recycle()
        tracker = null
        pointerId = MotionEvent.INVALID_POINTER_ID
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val distance = scroller.currY - flingY
        flingY = scroller.currY
        scrollBy(distance.toFloat())
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        scroller.forceFinished(true)
        super.onDetachedFromWindow()
    }

    private fun scrollBy(pixels: Float) {
        if (pixels == 0f) return
        val tickBefore = (travel / (tickGap * LARGE_TICK_EVERY)).toInt()
        travel += pixels
        if ((travel / (tickGap * LARGE_TICK_EVERY)).toInt() != tickBefore) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        onScroll?.invoke(pixels / density * GAIN)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(ground)
        val center = width / 2f
        val top = 44f * density
        val bottom = height - 14f * density
        val shift = Math.floorMod(-travel.toInt(), (tickGap * LARGE_TICK_EVERY).toInt()).toFloat()
        var index = -LARGE_TICK_EVERY
        while (true) {
            val y = top + shift + index * tickGap
            if (y > bottom) break
            if (y >= top) {
                val large = index % LARGE_TICK_EVERY == 0
                val half = (if (large) 11f else 6f) * density
                tickPaint.color = if (large) largeTick else smallTick
                canvas.drawLine(center - half, y, center + half, y, tickPaint)
            }
            index++
        }
        canvas.drawText(label, center, 28f * density, textPaint)
    }
}
