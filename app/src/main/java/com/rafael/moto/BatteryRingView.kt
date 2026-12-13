package com.rafael.moto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat

/**
 * Indicador circular da bateria (só visual).
 * Recebe o percentual já calculado pelo BatteryMonitor; não calcula nada.
 */
class BatteryRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val strokePx = 9f * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        color = ContextCompat.getColor(context, R.color.fr_track)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.fr_primary)
    }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.fr_ring_inner)
    }

    private val arc = RectF()
    private var shown = 0f // 0..100, valor desenhado (animado)
    private var animator: ValueAnimator? = null
    private var hasValue = false

    /** [pct] em 0..100, ou null quando ainda não há leitura (desenha só o trilho). */
    fun setProgress(pct: Int?, animate: Boolean = true) {
        if (pct == null) {
            animator?.cancel()
            hasValue = false
            shown = 0f
            invalidate()
            return
        }
        val target = pct.coerceIn(0, 100).toFloat()
        if (hasValue && target == shown) return
        animator?.cancel()
        if (!animate || !hasValue || !isAttachedToWindow) {
            shown = target
            hasValue = true
            invalidate()
            return
        }
        hasValue = true
        animator = ValueAnimator.ofFloat(shown, target).apply {
            duration = 600
            interpolator = DecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    fun setProgressColor(color: Int) {
        if (progressPaint.color == color) return
        progressPaint.color = color
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        if (size <= 0f) return
        val cx = paddingLeft + (width - paddingLeft - paddingRight) / 2f
        val cy = paddingTop + (height - paddingTop - paddingBottom) / 2f
        val r = size / 2f - strokePx / 2f
        arc.set(cx - r, cy - r, cx + r, cy + r)

        canvas.drawCircle(cx, cy, r - strokePx / 2f - 6f * density, innerPaint)
        canvas.drawCircle(cx, cy, r, trackPaint)
        if (hasValue && shown > 0f) {
            canvas.drawArc(arc, -90f, 360f * shown / 100f, false, progressPaint)
        }
    }
}
