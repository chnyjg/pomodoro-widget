package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 便签待办复选框：颜色跟正文一致（黑），未选 = 空心圆角方框，已选 = 黑底白勾。
 * 方框只占左侧 sizePx，右侧 gapPx 是留给后面文字的间距；固有宽 = sizePx + gapPx。
 */
class TodoBoxDrawable(
    private val sizePx: Int,
    private val checked: Boolean,
    private val gapPx: Int = 0
) : Drawable() {
    private val stroke = sizePx * 0.055f
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1A1A.toInt()
        style = if (checked) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = stroke
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = sizePx * 0.11f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    override fun getIntrinsicWidth(): Int = sizePx + gapPx

    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        // 画在 drawable 左上角 sizePx×sizePx 的方形内；右侧 gapPx 留空
        val s = sizePx.toFloat()
        val pad = stroke / 2f + 0.5f
        rect.set(pad, pad, s - pad, s - pad)
        val radius = s * 0.22f
        canvas.drawRoundRect(rect, radius, radius, boxPaint)
        if (checked) {
            path.reset()
            path.moveTo(rect.left + s * 0.23f, s * 0.54f)
            path.lineTo(rect.left + s * 0.44f, s * 0.73f)
            path.lineTo(rect.left + s * 0.78f, s * 0.28f)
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
