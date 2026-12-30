package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 便签左侧标签背景：左边一个半圆（直径 = 高度），右边半个正方形（高 = 高度，宽 = 高度/2）。
 * 用一条连续闭合路径绘制（圆弧接直线，无叠加接缝），外圈再勾一道深一档的细描边，边缘更光滑清晰。
 */
class NoteTagDrawable(
    color: Int,
    private val borderColor: Int = color,
    private val strokeWidth: Float = 0f
) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = borderColor
        style = Paint.Style.STROKE
        strokeWidth = this@NoteTagDrawable.strokeWidth
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val h = b.height().toFloat()
        if (h <= 0f) return
        val half = strokeWidth / 2f
        val l = b.left + half
        val t = b.top + half
        val rgt = b.right - half
        val btm = b.bottom - half
        val r = (btm - t) / 2f          // 半圆半径，直径 = 正方形边长
        val cx = l + r                  // 半圆直径所在竖线

        path.reset()
        // 单一闭合轮廓：上边 → 右边 → 下边 → 左半圆弧回到起点
        path.moveTo(cx, t)
        path.lineTo(rgt, t)
        path.lineTo(rgt, btm)
        path.lineTo(cx, btm)
        rect.set(l, t, l + 2 * r, btm)
        path.arcTo(rect, 90f, 180f, false)
        path.close()

        canvas.drawPath(path, fillPaint)
        if (strokeWidth > 0f) canvas.drawPath(path, strokePaint)
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        // 给 elevation 阴影用轮廓：整块大圆角近似左侧半圆 + 右侧方角的形状
        outline.setRoundRect(b, b.height() / 2f)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
