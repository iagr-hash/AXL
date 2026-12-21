package com.example.nvidiachat

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

// Separate small task blocks (scan, context, think, write). Idle blocks stay
// dim and calm. The active block pulses, finished blocks get a line below,
// and a soft light beam sweeps across while a task runs.
class PipelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var stages: Array<String> = arrayOf("SCAN", "CONTEXT", "THINK", "WRITE")

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var dp = 1f
    private var active = -1      // current block, -1 when none
    private var doneCount = 0    // blocks completed
    private var running = false
    private var failed = false
    private var startMs = 0L

    init {
        dp = resources.displayMetrics.density
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        haloPaint.style = Paint.Style.STROKE
        haloPaint.maskFilter = BlurMaskFilter(8f * dp, BlurMaskFilter.Blur.NORMAL)
    }

    fun setStages(names: Array<String>) {
        if (names.isNotEmpty()) {
            stages = names
            invalidate()
        }
    }

    // Starts a run. The view stays visible for the whole session.
    fun startPipeline() {
        running = true
        failed = false
        active = 0
        doneCount = 0
        startMs = SystemClock.uptimeMillis()
        visibility = VISIBLE
        invalidate()
    }

    fun setStage(index: Int) {
        val clamped = Math.max(0, Math.min(index, stages.size - 1))
        if (clamped != active) {
            active = clamped
            doneCount = clamped
            invalidate()
        }
    }

    // All blocks done, keep the finished state on screen.
    fun finishPipeline() {
        running = false
        failed = false
        active = -1
        doneCount = stages.size
        invalidate()
    }

    // Run stopped by an error: mark the current block, keep the rest dim.
    fun failPipeline() {
        running = false
        failed = true
        if (active < 0) {
            active = doneCount
        }
        invalidate()
    }

    // Back to the calm standby look.
    fun resetIdle() {
        if (running) {
            return
        }
        failed = false
        active = -1
        doneCount = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || stages.isEmpty()) {
            return
        }
        val now = SystemClock.uptimeMillis()
        var textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics
        )
        var padH = 11f * dp
        val gap = 6f * dp
        val minPadH = 5f * dp

        textPaint.textSize = textSize
        textPaint.letterSpacing = 0.09f

        // Fit the blocks in the width without clipping.
        val widths = FloatArray(stages.size)
        for (i in stages.indices) {
            widths[i] = textPaint.measureText(stages[i])
        }
        var need = 0f
        for (i in stages.indices) {
            need += widths[i] + padH * 2f + (if (i > 0) gap else 0f)
        }
        while (need > w - 2f * dp && padH > minPadH) {
            padH -= dp
            need = 0f
            for (i in stages.indices) {
                need += widths[i] + padH * 2f + (if (i > 0) gap else 0f)
            }
        }
        if (need > w - 2f * dp) {
            val scale = (w - 2f * dp) / need
            textSize *= scale
            textPaint.textSize = textSize
            for (i in stages.indices) {
                widths[i] = textPaint.measureText(stages[i])
            }
        }

        val top = 2f * dp
        val bottom = h - 2f * dp
        val boxH = bottom - top
        val radius = 9f * dp
        var x = dp
        val pulse = if (running) (0.5f + 0.5f * Math.sin(((now - startMs) / 260f).toDouble()).toFloat()) else 0f

        for (i in stages.indices) {
            val bw = widths[i] + padH * 2f
            rect.set(x, top, x + bw, bottom)
            val isActive = i == active
            val isDone = i < doneCount
            val isFailed = failed && i == active

            // Separate dark block.
            boxPaint.style = Paint.Style.FILL
            boxPaint.color = when {
                isFailed -> 0xFF2A1016.toInt()
                isActive -> 0xFF0C2A33.toInt()
                isDone -> 0xFF0A1F26.toInt()
                else -> 0xFF081318.toInt()
            }
            canvas.drawRoundRect(rect, radius, radius, boxPaint)

            // Soft border.
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = 1f * dp
            boxPaint.color = when {
                isFailed -> 0xFFB45A6A.toInt()
                isActive -> 0xFF4BDFCE.toInt()
                isDone -> 0xFF2E8F86.toInt()
                else -> 0xFF163A3C.toInt()
            }
            canvas.drawRoundRect(rect, radius, radius, boxPaint)

            // Pulsing halo on the active block.
            if (isActive) {
                haloPaint.strokeWidth = (2f + 2f * pulse) * dp
                haloPaint.color = withAlpha(0xFF4BDFCE.toInt(), (60 + 80 * pulse).toInt())
                rect.set(x - dp, top - dp, x + bw + dp, bottom + dp)
                canvas.drawRoundRect(rect, radius + dp, radius + dp, haloPaint)
                rect.set(x, top, x + bw, bottom)
            }

            // Soft metal text: light in the middle, darker at the sides.
            val edge: Int
            val mid: Int
            when {
                isFailed -> {
                    edge = 0xFFB87A86.toInt()
                    mid = 0xFFF0D2D8.toInt()
                }
                isActive -> {
                    edge = 0xFF9FE6DC.toInt()
                    mid = 0xFFE9FBF7.toInt()
                }
                isDone -> {
                    edge = 0xFF7FB6AF.toInt()
                    mid = 0xFFC4E6E0.toInt()
                }
                else -> {
                    edge = 0xFF456A68.toInt()
                    mid = 0xFF7A9E9A.toInt()
                }
            }
            val left = x.toInt()
            val right = (x + bw).toInt()
            textPaint.shader = LinearGradient(
                left.toFloat(), 0f, right.toFloat(), 0f,
                intArrayOf(edge, mid, edge), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            val baseline = top + boxH / 2f - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText(stages[i], x + bw / 2f, baseline, textPaint)

            // Thin finish line inside done blocks.
            if (isDone && !isActive) {
                linePaint.color = 0xFF3FBBAE.toInt()
                rect.set(x + radius, bottom - 3f * dp, x + bw - radius, bottom - 1.6f * dp)
                canvas.drawRoundRect(rect, dp, dp, linePaint)
            }

            x += bw + gap
        }

        // Moving scan beam over the blocks while a task runs.
        if (running) {
            val period = 2200f
            val phase = ((now - startMs) % period.toLong()) / period
            val beamW = 34f * dp
            val beamX = -beamW + phase * (w + beamW * 2f)
            beamPaint.shader = LinearGradient(
                beamX, 0f, beamX + beamW, 0f,
                intArrayOf(0x004BDFCE, 0x669FE6DC, 0x004BDFCE),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(beamX, 2f * dp, beamX + beamW, h - 2f * dp, beamPaint)
            postInvalidateOnAnimation()
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (Math.max(0, Math.min(255, alpha)) shl 24) or (color and 0x00FFFFFF)
    }
}
