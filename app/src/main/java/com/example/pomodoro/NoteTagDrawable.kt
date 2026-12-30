package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 便签左侧标签背景：左边一个半圆（直径 = 高度），右边半个正方形（高 = 高度，宽 = 高度/2）。
 * 整体外接正方形边长为高度，方形直边贴着右侧输入区。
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
        val r = h / 2f       // 半圆半径，直径 = 正方形边长 h
        path.reset()
        // 左半圆：圆心 (left + r, mid)，画左半弧（顶部→左侧→底部）
        rect.set(b.left.toFloat(), b.top.toFloat(), b.left + h, b.bottom.toFloat())
        path.addArc(rect, 90f, 180f)
        // 右半个正方形：宽 r、高 h，贴右半
        rect.set(b.left + r, b.top.toFloat(), b.left + h, b.bottom.toFloat())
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
