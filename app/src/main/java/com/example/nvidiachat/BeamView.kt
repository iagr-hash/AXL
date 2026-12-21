package com.example.nvidiachat

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

// Thin sci-fi light line: a calm dim rail with one soft light beam that
// travels from left to right, then starts again.
class BeamView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var startMs = SystemClock.uptimeMillis()
    private var animating = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startMs = SystemClock.uptimeMillis()
        animating = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animating = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            return
        }
        val dp = resources.displayMetrics.density
        val mid = h / 2f
        val railH = Math.max(1f, 1.2f * dp)

        // Dim rail.
        railPaint.shader = LinearGradient(
            0f, 0f, w, 0f,
            intArrayOf(0x003FD9C8, 0x553FD9C8, 0x003FD9C8),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, mid - railH / 2f, w, mid + railH / 2f, railPaint)

        // Moving beam.
        val period = 2800f
        val now = SystemClock.uptimeMillis()
        val phase = ((now - startMs) % period.toLong()) / period
        val beamW = 56f * dp
        val beamX = -beamW + phase * (w + beamW * 2f)
        val beamH = Math.max(2f, 2f * dp)
        beamPaint.shader = LinearGradient(
            beamX, 0f, beamX + beamW, 0f,
            intArrayOf(0x003FD9C8, 0xAA9FE6DC.toInt(), 0x003FD9C8),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(beamX, mid - beamH / 2f, beamX + beamW, mid + beamH / 2f, beamPaint)

        if (animating) {
            postInvalidateOnAnimation()
        }
    }
}
