package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 便签左侧标签背景：左边是正方形（略带小圆角），右边接一个同直径的半圆。
 * 整体宽度 = 高度 × 1.5，顶点恰好抵住右侧输入区。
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
        val s = h            // 正方形边长
        val r = h / 2f       // 半圆半径
        path.reset()
        // 左正方形（左两角 4dp 微圆角）
        rect.set(b.left.toFloat(), b.top.toFloat(), b.left + s, b.bottom.toFloat())
        path.addRoundRect(rect, 4f, 4f, Path.Direction.CW)
        // 右半圆：圆心 (left + s, mid)，只画右半弧
        rect.set(b.left + s - r, b.top.toFloat(), b.left + s + r, b.bottom.toFloat())
        path.addArc(rect, -90f, 180f)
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
