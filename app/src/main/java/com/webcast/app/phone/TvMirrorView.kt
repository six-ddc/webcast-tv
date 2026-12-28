package com.webcast.app.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

/** Shows the TV picture and forwards every finger on it as fractions (0..1) of that picture. */
class TvMirrorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onTouch: ((JSONObject) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pictureRect = RectF()
    private var frame: Bitmap? = null
    private var downX = 0f
    private var downY = 0f
    private var pastSlop = false

    fun setFrame(bitmap: Bitmap?) {
        val resized = bitmap?.width != frame?.width || bitmap?.height != frame?.height
        frame = bitmap
        if (resized) layoutPicture()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutPicture()
    }

    private fun layoutPicture() {
        val bmp = frame ?: return
        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val w = bmp.width * scale
        val h = bmp.height * scale
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        pictureRect.set(left, top, left + w, top + h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        frame?.let { canvas.drawBitmap(it, null, pictureRect, paint) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (frame == null || !pictureRect.contains(event.x, event.y)) return false
                downX = event.x
                downY = event.y
                pastSlop = false
                send("down", event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                pastSlop = true
                send("pointer_down", event)
            }
            MotionEvent.ACTION_MOVE -> {
                // The TV is larger than the phone, so small jitter would otherwise break taps there.
                if (!pastSlop && hypot(event.x - downX, event.y - downY) > touchSlop) pastSlop = true
                if (pastSlop) send("move", event)
            }
            MotionEvent.ACTION_POINTER_UP -> send("pointer_up", event)
            MotionEvent.ACTION_UP -> send("up", event)
            MotionEvent.ACTION_CANCEL -> send("cancel", event)
        }
        return true
    }

    private fun send(action: String, event: MotionEvent) {
        val holdStill = !pastSlop
        val pointers = JSONArray()
        for (i in 0 until event.pointerCount) {
            val x = if (holdStill) downX else event.getX(i)
            val y = if (holdStill) downY else event.getY(i)
            pointers.put(
                JSONObject()
                    .put("id", event.getPointerId(i))
                    .put("x", ((x - pictureRect.left) / pictureRect.width()).coerceIn(0f, 1f).toDouble())
                    .put("y", ((y - pictureRect.top) / pictureRect.height()).coerceIn(0f, 1f).toDouble())
            )
        }
        onTouch?.invoke(
            JSONObject()
                .put("type", "touch")
                .put("action", action)
                .put("index", event.actionIndex)
                .put("t", event.eventTime - event.downTime)
                .put("pointers", pointers)
        )
    }
}
