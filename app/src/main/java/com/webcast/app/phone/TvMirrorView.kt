package com.webcast.app.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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

    private companion object {
        const val MAX_ZOOM = 4f
    }

    var onTouch: ((JSONObject) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val pictureRect = Rect()
    private var pictureWidth = 16
    private var pictureHeight = 9
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        }
    )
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

    /** While true, gestures zoom and move the picture on the phone instead of reaching the TV. */
    var isAdjusting = false
        set(value) {
            field = value
            if (value && zoom == 1f) setZoom(2f, width / 2f, height / 2f)
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val fit = minOf(measuredWidth.toFloat() / pictureWidth, measuredHeight.toFloat() / pictureHeight)
        val w = (pictureWidth * fit * zoom).toInt()
        val h = (pictureHeight * fit * zoom).toInt()
        // Keep the picture from being dragged out of view.
        val limitX = ((w - measuredWidth) / 2f).coerceAtLeast(0f)
        val limitY = ((h - measuredHeight) / 2f).coerceAtLeast(0f)
        panX = panX.coerceIn(-limitX, limitX)
        panY = panY.coerceIn(-limitY, limitY)
        val left = ((measuredWidth - w) / 2f + panX).toInt()
        val top = ((measuredHeight - h) / 2f + panY).toInt()
        pictureRect.set(left, top, left + w, top + h)
        surfaceView.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }

    private fun setZoom(value: Float, focusX: Float, focusY: Float) {
        val next = value.coerceIn(1f, MAX_ZOOM)
        val ratio = next / zoom
        // The point under the fingers stays where it is.
        panX = (focusX - width / 2f) * (1 - ratio) + panX * ratio
        panY = (focusY - height / 2f) * (1 - ratio) + panY * ratio
        zoom = next
        requestLayout()
    }

    private fun adjust(event: MotionEvent) {
        scaleDetector.onTouchEvent(event)
        var x = 0f
        var y = 0f
        for (i in 0 until event.pointerCount) {
            x += event.getX(i) / event.pointerCount
            y += event.getY(i) / event.pointerCount
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            panX += x - lastFocusX
            panY += y - lastFocusY
            requestLayout()
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            // The average jumps when a finger lifts, so start again from the next move.
            val rest = (0 until event.pointerCount).filter { it != event.actionIndex }
            x = rest.map { event.getX(it) }.average().toFloat()
            y = rest.map { event.getY(it) }.average().toFloat()
        }
        lastFocusX = x
        lastFocusY = y
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        surfaceView.layout(pictureRect.left, pictureRect.top, pictureRect.right, pictureRect.bottom)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isAdjusting) {
            adjust(event)
            return true
        }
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
