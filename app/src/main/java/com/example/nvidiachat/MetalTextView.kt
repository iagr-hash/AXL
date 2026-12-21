package com.example.nvidiachat

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.TextView

// Text with a soft metal look: a light-to-dark-to-light gradient over the
// letters, plus an optional slow moving shine. Colors are muted so the text
// is easy on the eyes on the dark background.
class MetalTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TextView(context, attrs) {

    private var paletteId = PALETTE_TEAL
    private var shader: LinearGradient? = null
    private var matrix: Matrix? = null
    private var shineAnimator: ValueAnimator? = null
    private var widthPx = 0f

    // The android:tag attribute is applied after the view is built, so read it here.
    override fun onFinishInflate() {
        super.onFinishInflate()
        when (tag as? String) {
            "violet" -> paletteId = PALETTE_VIOLET
            "steel" -> paletteId = PALETTE_STEEL
            "teal" -> paletteId = PALETTE_TEAL
        }
        applyShader()
    }

    fun setPalette(palette: Int) {
        if (palette < 0 || palette >= COLORS.size) {
            return
        }
        paletteId = palette
        applyShader()
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        super.setText(text, type)
        applyShader()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyShader()
    }

    private fun applyShader() {
        // setText can run inside the TextView super constructor, before the
        // fields above are set. Make them here when that happens.
        val m = matrix ?: Matrix().also { matrix = it }
        if (paletteId !in COLORS.indices) {
            paletteId = PALETTE_TEAL
        }
        val cs = text
        val w = if (cs == null) 0f else paint.measureText(cs.toString())
        if (w <= 0f) {
            paint.shader = null
            return
        }
        widthPx = w
        val c = COLORS[paletteId]
        // Large tile so the gradient mirrors across the letters without a seam.
        val s = LinearGradient(0f, 0f, w, 0f, c, null, Shader.TileMode.MIRROR)
        shader = s
        paint.shader = s
        m.reset()
        s.setLocalMatrix(m)
    }

    // Slow side-to-side shine over the letters. Call once; it stops when the view detaches.
    fun startShimmer() {
        if (shineAnimator != null) {
            return
        }
        val anim = ValueAnimator.ofFloat(0.15f, 1.0f)
        anim.duration = 2600L
        anim.repeatMode = ValueAnimator.REVERSE
        anim.repeatCount = ValueAnimator.INFINITE
        anim.addUpdateListener { animation ->
            val s = shader
            val m = matrix
            if (s == null || m == null || widthPx <= 0f) {
                return@addUpdateListener
            }
            val f = animation.animatedValue as Float
            m.setTranslate(f * widthPx, 0f)
            s.setLocalMatrix(m)
            invalidate()
        }
        shineAnimator = anim
        anim.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        shineAnimator?.cancel()
        shineAnimator = null
    }

    companion object {
        const val PALETTE_TEAL = 0
        const val PALETTE_VIOLET = 1
        const val PALETTE_STEEL = 2

        private val COLORS = arrayOf(
            intArrayOf(0xFF6FA8A0.toInt(), 0xFFD6F2EC.toInt(), 0xFF5E9790.toInt(), 0xFFA8DDD4.toInt()), // soft teal metal
            intArrayOf(0xFF8E74B5.toInt(), 0xFFE2D4F8.toInt(), 0xFF7C65A1.toInt(), 0xFFC9B3E8.toInt()), // soft violet metal
            intArrayOf(0xFF8FA8A5.toInt(), 0xFFE2F0EE.toInt(), 0xFF76918E.toInt(), 0xFFB8D0CC.toInt())  // soft steel
        )
    }
}
