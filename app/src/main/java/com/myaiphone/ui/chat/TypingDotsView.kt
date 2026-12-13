package com.myaiphone.ui.chat

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.myaiphone.R

/**
 * Three pulsing dots used as the "assistant is thinking / typing" indicator.
 * A plain custom View keeps this cheap on an Android 8 device: one Paint, one
 * animator, no custom drawables per frame.
 */
class TypingDotsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.brand_mint)
        style = Paint.Style.FILL
    }

    private val density = resources.displayMetrics.density
    private val dotRadius = 3.5f * density
    private val gap = 5f * density

    private var animator: ValueAnimator? = null
    private var phase = 0f

    init {
        setWillNotDraw(false)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = ((dotRadius * 2 * 3) + (gap * 2) + paddingLeft + paddingRight).toInt()
        val desiredHeight = ((dotRadius * 2) + paddingTop + paddingBottom).toInt()
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = (height / 2).toFloat()
        val startX = paddingLeft + dotRadius
        for (i in 0 until 3) {
            // Each dot lags the previous one, giving a travelling pulse.
            val offset = ((phase + i * 0.22f) % 1f)
            val wave = 0.45f + 0.55f * (1f - kotlin.math.abs(offset - 0.5f) * 2f)
            paint.alpha = (wave * 255).toInt().coerceIn(40, 255)
            canvas.drawCircle(startX + i * (dotRadius * 2 + gap), cy, dotRadius * wave, paint)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) start() else stop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    fun start() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        phase = 0f
        invalidate()
    }
}
