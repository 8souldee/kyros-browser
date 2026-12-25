package com.kyros.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Silky-smooth VSync + delta-time physics virtual cursor for Android TV remotes.
 *
 * Improvements over stepped cursors:
 *  - Frame-rate-independent delta-time velocity with gentle precision ramp & coasting inertia
 *  - Independent directional flags (true diagonal movement + zero missed quick taps)
 *  - Proportional edge scrolling with smooth momentum tail
 *  - Real ACTION_DOWN / ACTION_UP press lifecycle (supports holds, scrubbers & long-press)
 *  - Throttled ACTION_HOVER_MOVE events so web buttons & video controls light up on hover
 *  - Zero-allocation Canvas drawing with soft squeeze, glowing click ripple & smooth fade-out
 */
class CursorOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onEdgeScroll(dy: Int)
        fun onDispatchTouch(event: MotionEvent)
        fun onDispatchHover(event: MotionEvent)
        fun onCursorModeChanged(active: Boolean)
        fun onFocusToolbarRequested()
    }

    var listener: Listener? = null

    private var cursorX = 0f
    private var cursorY = 0f
    private var initialized = false

    var cursorActive: Boolean = false
        private set

    private var pointerVisible: Boolean = false
    private var leftHeld = false
    private var rightHeld = false
    private var upHeld = false
    private var downHeld = false
    private var centerHeld = false
    private var centerDownTime = 0L

    private var velX = 0f
    private var velY = 0f
    private var scrollVel = 0f
    private var lastFrameMs = 0L
    private var lastHoverMs = 0L
    private var isLoopRunning = false

    // Tactile animation state (zero allocations in onDraw)
    private var pointerScale = 1f
    private var rippleRadius = 0f
    private var rippleAlpha = 0f
    private var pressSqueeze = false

    private val density = context.resources.displayMetrics.density
    private val minTapNudge = 8f * density
    private val baseMaxSpeedPxPerSec = 600f * density
    private var speedMultiplier = 1.0f
    private val maxSpeedPxPerSec: Float
        get() = baseMaxSpeedPxPerSec * speedMultiplier
    private val accelRate = 6.8f
    private val frictionRate = 16.5f
    private val edgeZonePx = 68f * density
    private val maxScrollPxPerSec = 980f * density
    var topEscapeZonePx: Float = 56f * density
    private val pointerRadius = 11f * density
    private val haloRadius = 19f * density

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#335B9BFF")
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E818181D")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F4F4F5")
        style = Paint.Style.STROKE
        strokeWidth = 2.1f * density
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#75000000")
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5B9BFF")
        style = Paint.Style.FILL
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5B9BFF")
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }

    fun setSpeedMultiplier(multiplier: Float) {
        speedMultiplier = multiplier.coerceIn(0.5f, 2.0f)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable {
        if (cursorActive && !hasDirectionInput() && !centerHeld && abs(velX) < 4f && abs(velY) < 4f) {
            pointerVisible = false
            animate()
                .alpha(0f)
                .setDuration(280L)
                .withEndAction {
                    if (!pointerVisible) visibility = GONE
                }
                .start()
        }
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!cursorActive) {
                isLoopRunning = false
                return
            }

            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(8L, 34L)) / 1000f
            lastFrameMs = now

            val dirX = (if (rightHeld) 1f else 0f) - (if (leftHeld) 1f else 0f)
            val dirY = (if (downHeld) 1f else 0f) - (if (upHeld) 1f else 0f)

            val mag = hypot(dirX.toDouble(), dirY.toDouble()).toFloat()
            val normX = if (mag > 0f) dirX / mag else 0f
            val normY = if (mag > 0f) dirY / mag else 0f

            if (mag > 0f) {
                val targetVx = normX * maxSpeedPxPerSec
                val targetVy = normY * maxSpeedPxPerSec
                val blend = (1f - exp(-accelRate * dt)).coerceIn(0f, 1f)
                velX += (targetVx - velX) * blend
                velY += (targetVy - velY) * blend
            } else {
                val decay = exp(-frictionRate * dt)
                velX *= decay
                velY *= decay
                if (abs(velX) < 8f) velX = 0f
                if (abs(velY) < 8f) velY = 0f
            }

            val prevX = cursorX
            val prevY = cursorY
            val maxX = (width - 8f).coerceAtLeast(8f)
            val maxY = (height - 8f).coerceAtLeast(8f)
            cursorX = (cursorX + velX * dt).coerceIn(8f, maxX)
            cursorY = (cursorY + velY * dt).coerceIn(8f, maxY)

            // Smooth proportional edge scrolling with gentle inertia tail
            var targetScroll = 0f
            if (downHeld && cursorY >= height - edgeZonePx) {
                val depth = ((cursorY - (height - edgeZonePx)) / edgeZonePx).coerceIn(0.25f, 1f)
                targetScroll = maxScrollPxPerSec * depth
            } else if (upHeld && cursorY <= edgeZonePx) {
                val depth = ((edgeZonePx - cursorY) / edgeZonePx).coerceIn(0.25f, 1f)
                targetScroll = -maxScrollPxPerSec * depth
            }

            if (targetScroll != 0f) {
                val sBlend = (1f - exp(-8f * dt)).coerceIn(0f, 1f)
                scrollVel += (targetScroll - scrollVel) * sBlend
            } else {
                scrollVel *= exp(-10f * dt)
                if (abs(scrollVel) < 12f) scrollVel = 0f
            }

            val dy = (scrollVel * dt).toInt()
            if (dy != 0) {
                listener?.onEdgeScroll(dy)
            }

            // Smooth pointer squeeze / release spring
            val targetScale = if (pressSqueeze) 0.80f else 1.0f
            pointerScale += (targetScale - pointerScale) * (1f - exp(-22f * dt))

            // Expand glowing click ripple
            if (rippleAlpha > 0f) {
                rippleRadius += 120f * density * dt
                rippleAlpha = (rippleAlpha - 2.6f * dt).coerceAtLeast(0f)
            }

            // Dispatch throttled hover event when moving (~12 Hz keeps web hover responsive without lag)
            if ((abs(cursorX - prevX) > 1.0f || abs(cursorY - prevY) > 1.0f) && now - lastHoverMs >= 80L) {
                lastHoverMs = now
                dispatchHover(now)
            }

            invalidate()

            val stillActive = hasDirectionInput() ||
                abs(velX) > 0f ||
                abs(velY) > 0f ||
                abs(scrollVel) > 0f ||
                rippleAlpha > 0.01f ||
                abs(pointerScale - targetScale) > 0.01f

            if (stillActive) {
                postOnAnimation(this)
            } else {
                isLoopRunning = false
                scheduleAutoHide()
            }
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
        handler.removeCallbacks(autoHideRunnable)
        removeCallbacks(frameRunnable)
        animate().cancel()
        isLoopRunning = false
        leftHeld = false
        rightHeld = false
        upHeld = false
        downHeld = false
        centerHeld = false
        pressSqueeze = false
        velX = 0f
        velY = 0f
        scrollVel = 0f
        rippleAlpha = 0f

        if (!active) {
            pointerVisible = false
            alpha = 0f
            visibility = GONE
        } else {
            if (!initialized && width > 0 && height > 0) {
                cursorX = width / 2f
                cursorY = height / 2f
                initialized = true
            }
            pointerVisible = true
            alpha = 0f
            visibility = VISIBLE
            animate().alpha(1f).setDuration(180L).start()
            scheduleAutoHide()
        }
        invalidate()
        listener?.onCursorModeChanged(active)
    }

    private fun hasDirectionInput(): Boolean = leftHeld || rightHeld || upHeld || downHeld

    private fun ensureLoopRunning() {
        if (!isLoopRunning) {
            isLoopRunning = true
            lastFrameMs = SystemClock.uptimeMillis()
            postOnAnimation(frameRunnable)
        }
    }

    private fun wakePointer() {
        handler.removeCallbacks(autoHideRunnable)
        if (!pointerVisible) {
            pointerVisible = true
            animate().cancel()
            alpha = 0f
            visibility = VISIBLE
            animate().alpha(1f).setDuration(160L).start()
            invalidate()
        }
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        if (cursorActive) {
            handler.postDelayed(autoHideRunnable, AUTO_HIDE_DELAY_MS)
        }
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!cursorActive) return false
        val code = event.keyCode
        val isDir = code == KeyEvent.KEYCODE_DPAD_LEFT ||
            code == KeyEvent.KEYCODE_DPAD_RIGHT ||
            code == KeyEvent.KEYCODE_DPAD_UP ||
            code == KeyEvent.KEYCODE_DPAD_DOWN

        if (isDir) {
            wakePointer()
            if (event.action == KeyEvent.ACTION_DOWN) {
                val isFirstPress = event.repeatCount == 0
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        leftHeld = true
                        if (isFirstPress) applyTapNudge(-1f, 0f)
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        rightHeld = true
                        if (isFirstPress) applyTapNudge(1f, 0f)
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (isFirstPress && cursorY <= topEscapeZonePx) {
                            upHeld = false
                            listener?.onFocusToolbarRequested()
                            return true
                        }
                        upHeld = true
                        if (isFirstPress) applyTapNudge(0f, -1f)
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        downHeld = true
                        if (isFirstPress) applyTapNudge(0f, 1f)
                    }
                }
                ensureLoopRunning()
            } else if (event.action == KeyEvent.ACTION_UP) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> leftHeld = false
                    KeyEvent.KEYCODE_DPAD_RIGHT -> rightHeld = false
                    KeyEvent.KEYCODE_DPAD_UP -> upHeld = false
                    KeyEvent.KEYCODE_DPAD_DOWN -> downHeld = false
                }
                ensureLoopRunning()
            }
            return true
        }

        if (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                scrollVel = -maxScrollPxPerSec * 1.35f
                ensureLoopRunning()
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                scrollVel = maxScrollPxPerSec * 1.35f
                ensureLoopRunning()
            }
            return true
        }

        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            wakePointer()
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                centerHeld = true
                pressSqueeze = true
                centerDownTime = SystemClock.uptimeMillis()
                rippleRadius = pointerRadius
                rippleAlpha = 0.9f
                val down = MotionEvent.obtain(centerDownTime, centerDownTime, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
                listener?.onDispatchTouch(down)
                down.recycle()
                ensureLoopRunning()
            } else if (event.action == KeyEvent.ACTION_UP && centerHeld) {
                centerHeld = false
                pressSqueeze = false
                val upTime = SystemClock.uptimeMillis()
                val up = MotionEvent.obtain(centerDownTime, upTime, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
                listener?.onDispatchTouch(up)
                up.recycle()
                ensureLoopRunning()
                scheduleAutoHide()
            }
            return true
        }

        return false
    }

    /** Guarantees even a sub-16ms quick remote tap moves cleanly & precisely. */
    private fun applyTapNudge(dx: Float, dy: Float) {
        val maxX = (width - 8f).coerceAtLeast(8f)
        val maxY = (height - 8f).coerceAtLeast(8f)
        cursorX = (cursorX + dx * minTapNudge).coerceIn(8f, maxX)
        cursorY = (cursorY + dy * minTapNudge).coerceIn(8f, maxY)
        velX = velX * 0.25f + dx * (maxSpeedPxPerSec * 0.12f)
        velY = velY * 0.25f + dy * (maxSpeedPxPerSec * 0.12f)
        invalidate()
    }

    private fun dispatchHover(timeMs: Long) {
        val hover = MotionEvent.obtain(
            timeMs, timeMs, MotionEvent.ACTION_HOVER_MOVE,
            cursorX, cursorY, 0
        ).apply {
            source = InputDevice.SOURCE_MOUSE
        }
        listener?.onDispatchHover(hover)
        hover.recycle()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorActive || !pointerVisible) return

        // Expanding glowing click ripple
        if (rippleAlpha > 0.01f) {
            ripplePaint.alpha = (rippleAlpha * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(cursorX, cursorY, rippleRadius, ripplePaint)
        }

        val r = pointerRadius * pointerScale
        canvas.drawCircle(cursorX, cursorY, haloRadius * pointerScale, haloPaint)
        canvas.drawCircle(cursorX + 1.8f * density, cursorY + 2.6f * density, r, shadowPaint)
        canvas.drawCircle(cursorX, cursorY, r, fillPaint)
        canvas.drawCircle(cursorX, cursorY, r, ringPaint)
        canvas.drawCircle(cursorX, cursorY, 3.2f * density * pointerScale, dotPaint)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(autoHideRunnable)
        removeCallbacks(frameRunnable)
        isLoopRunning = false
        super.onDetachedFromWindow()
    }

    companion object {
        private const val AUTO_HIDE_DELAY_MS = 3800L
    }
}
