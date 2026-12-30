package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 便签左侧标签背景：左边是一个半圆（圆头），右边接正方形，方形贴着右侧输入区。
 * 整体宽度 = 高度 × 1.5。
 */
class NoteTagDrawable(color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val h = b.height().toFloat()
        if (h <= 0f) return
        val r = h / 2f       // 半圆半径
        val s = h            // 正方形边长
        path.reset()
        // 左半圆：圆心 (left + r, mid)，只画左半弧
        rect.set(b.left.toFloat(), b.top.toFloat(), b.left + 2 * r, b.bottom.toFloat())
        path.addArc(rect, 90f, 180f)
        // 右正方形（右两角 4dp 微圆角）
        rect.set(b.left + r, b.top.toFloat(), b.left + r + s, b.bottom.toFloat())
        path.addRoundRect(rect, 4f, 4f, Path.Direction.CW)
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
