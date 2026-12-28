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

    private var cursorVisible = false
    private var clickRippleRadius = 0f
    private var clickRippleAlpha = 0
    private var rippleColor = Color.parseColor("#38BDF8")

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
        color = Color.parseColor("#38BDF8")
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
        cursorX = (cursorX + dx).coerceIn(0f, width.toFloat())
        cursorY = (cursorY + dy).coerceIn(0f, height.toFloat())
        showTemporarily()
    }

    fun triggerClickRipple(isRightClick: Boolean = false) {
        showTemporarily()
        rippleColor = if (isRightClick) Color.parseColor("#F59E0B") else Color.parseColor("#38BDF8")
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
