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
        // ImageSpan 不一定会先给 Drawable 设 bounds，空 bounds 时按固有尺寸兜底，否则整块什么都不会画
        val w = if (b.width() > 0) b.width().toFloat() else sizePx.toFloat()
        val h = if (b.height() > 0) b.height().toFloat() else sizePx.toFloat()
        val left = if (b.width() > 0) b.left.toFloat() else 0f
        val top = if (b.height() > 0) b.top.toFloat() else 0f
        val pad = sizePx * 0.09f + 0.5f
        rect.set(left + pad, top + pad, left + w - pad, top + h - pad)
        val radius = w * 0.22f
        canvas.drawRoundRect(rect, radius, radius, boxPaint)
        if (checked) {
            path.reset()
            path.moveTo(rect.left + w * 0.23f, top + h * 0.54f)
            path.lineTo(rect.left + w * 0.44f, top + h * 0.73f)
            path.lineTo(rect.left + w * 0.78f, top + h * 0.28f)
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
