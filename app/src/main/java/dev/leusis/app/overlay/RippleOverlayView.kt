package dev.leusis.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.DecelerateInterpolator

internal class RippleOverlayView(context: Context) : View(context) {
    private var rx = -1f
    private var ry = -1f
    private var progress = 1f
    private var animator: ValueAnimator? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
        color = Color.parseColor("#10B981")
    }

    fun triggerRipple(x: Float, y: Float) {
        rx = x
        ry = y
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 400L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (progress >= 1f || rx < 0f) return
        val radius = 20f + 90f * progress
        paint.alpha = ((1f - progress) * 230).toInt()
        canvas.drawCircle(rx, ry, radius, paint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
