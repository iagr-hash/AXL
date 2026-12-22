package com.example.nvidiachat

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import kotlin.math.sin

// Sci-fi background that shows working tasks: BUILD, EDIT, RUN, TEST, FIX,
// PUSH and more. Words stream along faint lanes with glowing nodes, while a
// scan beam sweeps the screen. When the assistant works the flow is brighter
// and faster. When idle it stays calm and dim so the chat is easy to read.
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
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val taskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerPath = Path()

    private var stars: Array<Star> = emptyArray()
    private var startMs = SystemClock.uptimeMillis()
    private var animating = false
    private var working = false
    private var activeTask = ""
    private var dp = 1f
    private var maxWordWidth = 0f

    init {
        dp = resources.displayMetrics.density
        taskPaint.typeface = Typeface.DEFAULT_BOLD
        taskPaint.textAlign = Paint.Align.LEFT
        nodePaint.style = Paint.Style.STROKE
        boxPaint.style = Paint.Style.STROKE
        linePaint.strokeWidth = Math.max(1f, 0.8f * dp)
        buildStars()
    }

    // Working mode: brighter and faster task flow. Idle mode is calm.
    fun setWorking(isWorking: Boolean) {
        if (working != isWorking) {
            working = isWorking
            invalidate()
        }
    }

    // Highlights the task that runs now. Pass "" to clear it.
    fun setActiveTask(task: String) {
        val clean = task.trim().uppercase()
        if (activeTask != clean) {
            activeTask = clean
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startMs = SystemClock.uptimeMillis()
        animating = true
        invalidate()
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
        val count = 26
        stars = Array(count) { i ->
            Star().apply {
                x = (((sin(i * 12.9898) * 43758.5453) % 1.0 + 1.0) % 1.0).toFloat()
                y = (((sin(i * 78.233) * 12543.123) % 1.0 + 1.0) % 1.0).toFloat()
                size = (0.6f + 0.9f * ((sin(i * 4.1) + 1.0) / 2.0).toFloat()) * dp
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

        // Deep space base and soft light pool.
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        // Faint drifting stars.
        if (stars.isEmpty()) {
            buildStars()
        }
        starPaint.style = Paint.Style.FILL
        val starBoost = if (working) 14 else 0
        for (s in stars) {
            val sx = ((s.x + t * s.speed * 0.01f) % 1f) * w
            val sy = ((s.y - t * s.speed * 0.004f + 1f) % 1f) * h
            val alpha = (28 + starBoost + 38 * (0.5f + 0.5f * sin((t * 0.7f + s.phase).toDouble()).toFloat())).toInt()
            starPaint.color = (alpha shl 24) or 0x9FE6DC
            canvas.drawCircle(sx, sy, s.size, starPaint)
        }

        // Perspective grid on the bottom part, faster while working.
        val horizon = h * 0.74f
        val gridSpeed = if (working) 0.22f else 0.07f
        linePaint.color = if (working) 0x2A2E8F86 else 0x1F2E8F86
        val slide = (t * gridSpeed) % 1f
        for (i in 0 until 9) {
            val f = (i + slide) / 9f
            val y = horizon + (h - horizon) * f * f
            val inset = w * 0.08f * (1f - f)
            canvas.drawLine(inset, y, w - inset, y, linePaint)
        }
        linePaint.color = if (working) 0x1D2E8F86 else 0x162E8F86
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

        // Working task lanes.
        drawTaskLanes(canvas, w, h, t)

        // Soft scan beam across the tasks while working.
        if (working) {
            val period = 1900f
            val phase = ((now - startMs) % period.toLong()) / period
            val beamW = 56f * dp
            val beamX = -beamW + phase * (w + beamW * 2f)
            beamPaint.shader = LinearGradient(
                beamX, 0f, beamX + beamW, 0f,
                intArrayOf(0x004BDFCE, 0x3D9FE6DC, 0x004BDFCE),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(beamX, 0f, beamX + beamW, h, beamPaint)
        }

        if (animating) {
            postInvalidateOnAnimation()
        }
    }

    // Draws the task words in separate horizontal lanes. Lanes move in
    // opposite directions so the screen looks alive.
    private fun drawTaskLanes(canvas: Canvas, w: Float, h: Float, t: Float) {
        val textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics
        )
        taskPaint.textSize = textSize
        taskPaint.letterSpacing = 0.14f
        if (maxWordWidth <= 0f) {
            for (label in TASKS) {
                val mw = taskPaint.measureText(label)
                if (mw > maxWordWidth) {
                    maxWordWidth = mw
                }
            }
        }
        val top = h * 0.17f
        val step = h * 0.115f
        val cycleW = w + maxWordWidth * 2.6f
        val speed = if (working) 52f * dp else 13f * dp
        val baseAlpha = if (working) 84 else 40

        for (lane in 0 until LANES) {
            val words = laneWords[lane]
            if (words.isEmpty()) {
                continue
            }
            val y = top + lane * step
            val dir = if (lane % 2 == 0) 1f else -1f

            // Faint circuit track for this lane.
            linePaint.color = if (working) 0x222E8F86 else 0x132E8F86
            canvas.drawLine(0f, y + textSize * 0.55f, w, y + textSize * 0.55f, linePaint)

            val spacing = cycleW / words.size
            val raw = t * speed * dir
            val offset = ((raw % cycleW) + cycleW) % cycleW
            for (i in words.indices) {
                val label = words[i]
                val tw = taskPaint.measureText(label)
                var x = ((offset + i * spacing) % cycleW + cycleW) % cycleW - maxWordWidth * 1.25f
                x = x % cycleW
                if (x > w + dp || x + tw + 16f * dp < 0f) {
                    continue
                }
                val isActive = working && activeTask.isNotEmpty() && label == activeTask
                val pulse = 0.5f + 0.5f * sin((t * 5f + lane).toDouble()).toFloat()

                // Diamond node marker before each task word.
                val nx = x - 8f * dp
                val ny = y + textSize * 0.55f
                markerPath.reset()
                markerPath.moveTo(nx, ny - 3.2f * dp)
                markerPath.lineTo(nx + 3.2f * dp, ny)
                markerPath.lineTo(nx, ny + 3.2f * dp)
                markerPath.lineTo(nx - 3.2f * dp, ny)
                markerPath.close()
                nodePaint.strokeWidth = 1f * dp
                nodePaint.color = withAlpha(
                    if (isActive) 0xFF9FE6DC.toInt() else 0xFF33C9BC.toInt(),
                    if (isActive) 190 else baseAlpha
                )
                canvas.drawPath(markerPath, nodePaint)

                if (isActive) {
                    boxPaint.strokeWidth = 1f * dp
                    boxPaint.color = withAlpha(0xFF4BDFCE.toInt(), (130 + 80 * pulse).toInt())
                    canvas.drawRoundRect(
                        x - 5f * dp, y - 4f * dp, x + tw + 6f * dp, y + textSize + 7f * dp,
                        6f * dp, 6f * dp, boxPaint
                    )
                    taskPaint.color = 0xFFE9FBF7.toInt()
                } else {
                    taskPaint.color = withAlpha(0xFF9FE6DC.toInt(), baseAlpha)
                }
                canvas.drawText(label, x, y + textSize, taskPaint)
                if (working && !isActive && ((i + lane) % 2 == 0)) {
                    // Small moving pulse dot after the word.
                    val dx = x + tw + 9f * dp + 6f * dp * pulse
                    nodePaint.style = Paint.Style.FILL
                    nodePaint.color = withAlpha(0xFF4BDFCE.toInt(), (70 + 90 * pulse).toInt())
                    canvas.drawCircle(dx, ny, 1.4f * dp, nodePaint)
                    nodePaint.style = Paint.Style.STROKE
                }
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (Math.max(0, Math.min(255, alpha)) shl 24) or (color and 0x00FFFFFF)
    }

    companion object {
        private const val LANES = 4

        // Tasks shown in the animated background. Order fills the lanes.
        private val TASKS = arrayOf(
            "BUILD", "EDIT", "RUN", "READ",
            "THINK", "FIX", "DEBUG", "SCAN",
            "WRITE", "PUSH", "CHECK", "CONTEXT",
            "TEST", "PLAN"
        )

        private val laneWords: Array<Array<String>> = Array(LANES) { lane ->
            TASKS.filterIndexed { i, _ -> i % LANES == lane }.toTypedArray()
        }
    }
}
