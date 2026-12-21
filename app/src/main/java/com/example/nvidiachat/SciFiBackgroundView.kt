package com.example.nvidiachat

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

// Calm sci-fi background: dim stars that drift and twinkle, a slow radar
// sweep, and a faint perspective grid at the bottom. Low contrast so it never
// fights with the text on top. All shaders are made once per size.
class SciFiBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class Star {
        var x = 0f
        var y = 0f
        var size = 0f
        var speed = 0f
        var phase = 0f
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var stars: Array<Star> = emptyArray()
    private var startMs = SystemClock.uptimeMillis()
    private var animating = false
    private var dp = 1f

    init {
        dp = resources.displayMetrics.density
        ringPaint.style = Paint.Style.STROKE
        linePaint.strokeWidth = Math.max(1f, 0.8f * dp)
        radarPaint.shader = SweepGradient(
            0f, 0f,
            intArrayOf(0x0000D9C4, 0x002ED6C4, 0x2A2ED6C4, 0x0000D9C4),
            floatArrayOf(0f, 0.86f, 0.97f, 1f)
        )
        buildStars()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startMs = SystemClock.uptimeMillis()
        animating = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animating = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) {
            return
        }
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF05080D.toInt(), 0xFF060E15.toInt(), 0xFF07141A.toInt(), 0xFF050B10.toInt()),
            floatArrayOf(0f, 0.45f, 0.8f, 1f), Shader.TileMode.CLAMP
        )
        glowPaint.shader = RadialGradient(
            w * 0.15f, h * 0.12f, w * 0.7f,
            intArrayOf(0x2233C9BC, 0x00000000), null, Shader.TileMode.CLAMP
        )
    }

    private fun buildStars() {
        val count = 48
        stars = Array(count) { i ->
            Star().apply {
                x = (((sin(i * 12.9898) * 43758.5453) % 1.0 + 1.0) % 1.0).toFloat()
                y = (((sin(i * 78.233) * 12543.123) % 1.0 + 1.0) % 1.0).toFloat()
                size = (0.7f + 1.0f * ((sin(i * 4.1) + 1.0) / 2.0).toFloat()) * dp
                speed = 0.06f + 0.14f * ((sin(i * 2.7) + 1.0) / 2.0).toFloat()
                phase = i * 0.9f
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            return
        }
        val now = SystemClock.uptimeMillis()
        val t = (now - startMs) / 1000f

        // Deep space base.
        canvas.drawRect(0f, 0f, w, h, fillPaint)

        // Soft light pool.
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        // Slow radar sweep in the upper right.
        val cx = w * 0.86f
        val cy = h * 0.16f
        val radius = 120f * dp
        val sweepDeg = (t * 16f) % 360f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(sweepDeg)
        canvas.drawCircle(0f, 0f, radius, radarPaint)
        canvas.restore()
        ringPaint.strokeWidth = 1f * dp
        ringPaint.color = 0x2533C9BC
        canvas.drawCircle(cx, cy, radius, ringPaint)
        canvas.drawCircle(cx, cy, radius * 0.62f, ringPaint)
        canvas.drawCircle(cx, cy, radius * 0.3f, ringPaint)

        // Faint drifting stars.
        if (stars.isEmpty()) {
            buildStars()
        }
        starPaint.style = Paint.Style.FILL
        for (s in stars) {
            val sx = ((s.x + t * s.speed * 0.01f) % 1f) * w
            val sy = ((s.y - t * s.speed * 0.004f + 1f) % 1f) * h
            val alpha = (34 + 42 * (0.5f + 0.5f * sin((t * 0.7f + s.phase).toDouble()).toFloat())).toInt()
            starPaint.color = (alpha shl 24) or 0x9FE6DC
            canvas.drawCircle(sx, sy, s.size, starPaint)
        }

        // Perspective grid on the bottom third.
        val horizon = h * 0.74f
        linePaint.color = 0x1F2E8F86
        val slide = (t * 0.08f) % 1f
        for (i in 0 until 9) {
            val f = (i + slide) / 9f
            val y = horizon + (h - horizon) * f * f
            val inset = w * 0.08f * (1f - f)
            canvas.drawLine(inset, y, w - inset, y, linePaint)
        }
        linePaint.color = 0x162E8F86
        val vx = w * 0.5f
        for (i in -7..7) {
            val xb = vx + i * w * 0.16f
            canvas.drawLine(vx, horizon, xb, h, linePaint)
        }

        // Horizon haze.
        linePaint.color = 0x3333C9BC
        linePaint.strokeWidth = 1.2f * dp
        canvas.drawLine(0f, horizon, w, horizon, linePaint)
        linePaint.strokeWidth = Math.max(1f, 0.8f * dp)

        if (animating) {
            postInvalidateOnAnimation()
        }
    }
}
