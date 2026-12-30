package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** 便签待办复选框：未选 = 灰色圆角空心方框，已选 = 灰底白勾 */
class TodoBoxDrawable(private val sizePx: Int, private val checked: Boolean) : Drawable() {
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A8A8A.toInt()
        style = if (checked) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = sizePx * 0.09f
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = sizePx * 0.12f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val pad = sizePx * 0.09f + 0.5f
        rect.set(b.left + pad, b.top + pad, b.right - pad, b.bottom - pad)
        val radius = w * 0.22f
        canvas.drawRoundRect(rect, radius, radius, boxPaint)
        if (checked) {
            path.reset()
            path.moveTo(rect.left + w * 0.23f, b.top + h * 0.54f)
            path.lineTo(rect.left + w * 0.44f, b.top + h * 0.73f)
            path.lineTo(rect.left + w * 0.78f, b.top + h * 0.28f)
            canvas.drawPath(path, checkPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        boxPaint.alpha = alpha
        checkPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        boxPaint.colorFilter = colorFilter
        checkPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
