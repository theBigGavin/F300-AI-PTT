package com.f300.aiptt

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min

class PulseView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var color = Color.parseColor("#70E1BC")
    private var active = false
    private var phase = 0f
    private var animator: ValueAnimator? = null

    fun setState(colorValue: Int, animate: Boolean) {
        color = colorValue
        active = animate
        if (active && isAttachedToWindow) startAnimation() else stopAnimation()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) startAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun startAnimation() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1300
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
        phase = 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val base = size * 0.25f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.025f
        paint.color = color
        paint.alpha = if (active) (170 * (1f - phase)).toInt() else 45
        val radius = base * (1.15f + if (active) phase * 0.55f else 0f)
        canvas.drawCircle(cx, cy, radius, paint)
        paint.alpha = 45
        canvas.drawCircle(cx, cy, base * 1.12f, paint)

        paint.style = Paint.Style.FILL
        paint.alpha = 255
        val mic = RectF(cx - size * 0.09f, cy - size * 0.17f, cx + size * 0.09f, cy + size * 0.055f)
        canvas.drawRoundRect(mic, size * 0.09f, size * 0.09f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.04f
        paint.strokeCap = Paint.Cap.ROUND
        val cradle = RectF(cx - size * 0.15f, cy - size * 0.04f, cx + size * 0.15f, cy + size * 0.15f)
        canvas.drawArc(cradle, 0f, 180f, false, paint)
        canvas.drawLine(cx, cy + size * 0.15f, cx, cy + size * 0.22f, paint)
        canvas.drawLine(cx - size * 0.08f, cy + size * 0.22f, cx + size * 0.08f, cy + size * 0.22f, paint)
    }
}
