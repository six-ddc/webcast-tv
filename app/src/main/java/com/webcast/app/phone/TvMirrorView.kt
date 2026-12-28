package com.webcast.app.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.ViewConfiguration
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

/** Shows the TV picture and forwards every finger on it as fractions (0..1) of that picture. */
class TvMirrorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var onTouch: ((JSONObject) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val pictureRect = Rect()
    private var pictureWidth = 16
    private var pictureHeight = 9
    private var downX = 0f
    private var downY = 0f
    private var pastSlop = false

    val surfaceView = SurfaceView(context)

    /** Touches are ignored until a picture is visible. */
    var acceptsTouch = false

    init {
        addView(surfaceView)
    }

    fun setPictureSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        pictureWidth = width
        pictureHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val scale = minOf(measuredWidth.toFloat() / pictureWidth, measuredHeight.toFloat() / pictureHeight)
        val w = (pictureWidth * scale).toInt()
        val h = (pictureHeight * scale).toInt()
        val left = (measuredWidth - w) / 2
        val top = (measuredHeight - h) / 2
        pictureRect.set(left, top, left + w, top + h)
        surfaceView.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        surfaceView.layout(pictureRect.left, pictureRect.top, pictureRect.right, pictureRect.bottom)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!acceptsTouch || !pictureRect.contains(event.x.toInt(), event.y.toInt())) return false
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
