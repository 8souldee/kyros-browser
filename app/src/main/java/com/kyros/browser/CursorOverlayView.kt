package com.kyros.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class CursorOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onEdgeScroll(dy: Int)
        fun onDispatchTouch(event: MotionEvent)
        fun onCursorModeChanged(active: Boolean)
    }

    var listener: Listener? = null

    private var cursorX = 0f
    private var cursorY = 0f
    private var initialized = false

    var cursorActive: Boolean = false
        private set

    private var vx = 0f
    private var vy = 0f
    private var holdTicks = 0
    private var isTickRunning = false

    private val density = context.resources.displayMetrics.density
    private val baseSpeed = 9f * density
    private val maxSpeed = 28f * density
    private val edgeMargin = 48f * density
    private val scrollStep = (18f * density).toInt()
    private val pointerRadius = 11f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E67C5CFF")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66000000")
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FB542B")
        style = Paint.Style.FILL
    }

    private val handler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!cursorActive || (vx == 0f && vy == 0f)) {
                isTickRunning = false
                holdTicks = 0
                return
            }
            holdTicks++
            val accel = (1f + holdTicks * 0.14f).coerceAtMost(maxSpeed / baseSpeed)
            cursorX = (cursorX + vx * baseSpeed * accel).coerceIn(8f, (width - 8f).coerceAtLeast(8f))
            cursorY = (cursorY + vy * baseSpeed * accel).coerceIn(8f, (height - 8f).coerceAtLeast(8f))

            if (vy < 0 && cursorY <= edgeMargin) {
                listener?.onEdgeScroll(-scrollStep)
            } else if (vy > 0 && cursorY >= height - edgeMargin) {
                listener?.onEdgeScroll(scrollStep)
            }

            invalidate()
            handler.postDelayed(this, 16L)
        }
    }

    init {
        isFocusable = false
        isClickable = false
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initialized && w > 0 && h > 0) {
            cursorX = w / 2f
            cursorY = h / 2f
            initialized = true
        }
    }

    fun setCursorMode(active: Boolean) {
        if (cursorActive == active) return
        cursorActive = active
        if (!active) {
            vx = 0f
            vy = 0f
            holdTicks = 0
            handler.removeCallbacks(tickRunnable)
            isTickRunning = false
        } else if (!initialized && width > 0 && height > 0) {
            cursorX = width / 2f
            cursorY = height / 2f
            initialized = true
        }
        visibility = if (active) VISIBLE else GONE
        invalidate()
        listener?.onCursorModeChanged(active)
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!cursorActive) return false
        val code = event.keyCode
        val isDir = code == KeyEvent.KEYCODE_DPAD_LEFT ||
            code == KeyEvent.KEYCODE_DPAD_RIGHT ||
            code == KeyEvent.KEYCODE_DPAD_UP ||
            code == KeyEvent.KEYCODE_DPAD_DOWN

        if (isDir) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> vx = -1f
                    KeyEvent.KEYCODE_DPAD_RIGHT -> vx = 1f
                    KeyEvent.KEYCODE_DPAD_UP -> vy = -1f
                    KeyEvent.KEYCODE_DPAD_DOWN -> vy = 1f
                }
                if (!isTickRunning) {
                    isTickRunning = true
                    holdTicks = 0
                    handler.post(tickRunnable)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> vx = 0f
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> vy = 0f
                }
                if (abs(vx) < 0.1f && abs(vy) < 0.1f) {
                    holdTicks = 0
                    handler.removeCallbacks(tickRunnable)
                    isTickRunning = false
                }
            }
            return true
        }

        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_UP) {
                simulateTap()
            }
            return true
        }

        return false
    }

    private fun simulateTap() {
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
        val up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
        listener?.onDispatchTouch(down)
        listener?.onDispatchTouch(up)
        down.recycle()
        up.recycle()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorActive) return
        canvas.drawCircle(cursorX + 2f * density, cursorY + 3f * density, pointerRadius, shadowPaint)
        canvas.drawCircle(cursorX, cursorY, pointerRadius, fillPaint)
        canvas.drawCircle(cursorX, cursorY, pointerRadius, ringPaint)
        canvas.drawCircle(cursorX, cursorY, 3.2f * density, dotPaint)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tickRunnable)
        isTickRunning = false
        super.onDetachedFromWindow()
    }
}
