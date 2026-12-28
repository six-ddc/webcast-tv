package com.webcast.app.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View

class CursorOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var cursorX: Float = 960f
        private set
    var cursorY: Float = 540f
        private set

    private companion object {
        val ACCENT = Color.parseColor("#F2C14E")
    }

    private var scrolling = false
    private val endScrollRunnable = Runnable {
        scrolling = false
        invalidate()
    }
    private var cursorVisible = false
    private var clickRippleRadius = 0f
    private var clickRippleAlpha = 0
    private var rippleColor = Color.parseColor("#F2C14E")

    private val handler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable {
        cursorVisible = false
        invalidate()
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(8f, 0f, 3f, Color.argb(180, 0, 0, 0))
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeJoin = Paint.Join.ROUND
    }

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F2C14E")
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }

    private val pointerPath = Path()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = false
        isFocusable = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            cursorX = w / 2f
            cursorY = h / 2f
        }
    }

    fun moveBy(dx: Float, dy: Float) {
        if (width <= 0 || height <= 0) return
        scrolling = false
        cursorX = (cursorX + dx).coerceIn(0f, width.toFloat())
        cursorY = (cursorY + dy).coerceIn(0f, height.toFloat())
        showTemporarily()
    }

    /** [x] and [y] are pixels in this view. */
    fun moveTo(x: Float, y: Float) = moveBy(x - cursorX, y - cursorY)

    fun triggerClickRipple(isRightClick: Boolean = false) {
        showTemporarily()
        rippleColor = if (isRightClick) Color.parseColor("#F39A8B") else Color.parseColor("#F2C14E")
        clickRippleRadius = 6f
        clickRippleAlpha = 235
        animateRipple()
    }

    fun toggleVisibility(): Boolean {
        cursorVisible = !cursorVisible
        handler.removeCallbacks(autoHideRunnable)
        if (cursorVisible) handler.postDelayed(autoHideRunnable, 8000L)
        invalidate()
        return cursorVisible
    }

    fun setDragging(value: Boolean) {
        fillPaint.color = if (value) ACCENT else Color.WHITE
        showTemporarily()
    }

    /** Shows up and down arrows instead of the pointer until scrolling pauses. */
    fun showScrolling() {
        scrolling = true
        handler.removeCallbacks(endScrollRunnable)
        handler.postDelayed(endScrollRunnable, 500L)
        showTemporarily()
    }

    fun hide() {
        if (!cursorVisible) return
        handler.removeCallbacks(autoHideRunnable)
        cursorVisible = false
        invalidate()
    }

    private fun showTemporarily() {
        cursorVisible = true
        handler.removeCallbacks(autoHideRunnable)
        handler.postDelayed(autoHideRunnable, 5000L)
        invalidate()
    }

    private fun animateRipple() {
        if (clickRippleAlpha <= 0) return
        clickRippleRadius += 4.8f
        clickRippleAlpha = (clickRippleAlpha - 26).coerceAtLeast(0)
        invalidate()
        if (clickRippleAlpha > 0) postDelayed({ animateRipple() }, 16L)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorVisible) return

        if (clickRippleAlpha > 0) {
            ripplePaint.color = rippleColor
            ripplePaint.alpha = clickRippleAlpha
            canvas.drawCircle(cursorX, cursorY, clickRippleRadius, ripplePaint)
        }

        pointerPath.reset()
        if (scrolling) {
            for (direction in intArrayOf(-1, 1)) {
                pointerPath.moveTo(cursorX, cursorY + direction * 30f)
                pointerPath.lineTo(cursorX - 15f, cursorY + direction * 10f)
                pointerPath.lineTo(cursorX + 15f, cursorY + direction * 10f)
                pointerPath.close()
            }
            canvas.drawPath(pointerPath, fillPaint)
            canvas.drawPath(pointerPath, strokePaint)
            return
        }
        pointerPath.moveTo(cursorX, cursorY)
        pointerPath.lineTo(cursorX, cursorY + 34f)
        pointerPath.lineTo(cursorX + 9f, cursorY + 26f)
        pointerPath.lineTo(cursorX + 16f, cursorY + 38f)
        pointerPath.lineTo(cursorX + 21f, cursorY + 35f)
        pointerPath.lineTo(cursorX + 14f, cursorY + 23f)
        pointerPath.lineTo(cursorX + 25f, cursorY + 23f)
        pointerPath.close()

        canvas.drawPath(pointerPath, fillPaint)
        canvas.drawPath(pointerPath, strokePaint)
    }
}
