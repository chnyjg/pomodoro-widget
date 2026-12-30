package com.example.pomodoro

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.style.ImageSpan

/**
 * 行内复选框：垂直方向相对文字中线居中（不用基线下沉对齐，避免偏上），
 * 不改变行高；宽度用 drawable 固有宽（含右侧留白），自然与后文留出间距。
 */
class CenteredImageSpan(private val box: Drawable) : ImageSpan(box) {
    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        box.setBounds(0, 0, box.intrinsicWidth, box.intrinsicHeight)
        if (fm != null) {
            val p = paint.fontMetricsInt
            fm.ascent = p.ascent
            fm.descent = p.descent
            fm.top = p.top
            fm.bottom = p.bottom
            fm.leading = 0
        }
        return box.intrinsicWidth
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        val d = drawable
        val fm = paint.fontMetricsInt
        // y 是文字基线；(ascent+descent)/2 约为文字中线相对基线的偏移
        val centerY = y + (fm.ascent + fm.descent) / 2f
        canvas.save()
        canvas.translate(x, centerY - d.intrinsicHeight / 2f)
        d.draw(canvas)
        canvas.restore()
    }
}
