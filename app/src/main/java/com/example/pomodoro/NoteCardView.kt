package com.example.pomodoro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout

/**
 * 便签纸卡片：自绘圆角矩形背景，支持从右侧动态裁剪（visibleWidth）。
 * 裁剪时左右两端都保持圆角；子视图（文字）只做绘制裁剪，位置不变，
 * 因此左侧圆角和文字左内边距在左滑过程中始终保持。
 */
class NoteCardView(context: Context) : FrameLayout(context) {

    var bgColor: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    var cornerRadius: Float = 0f
        set(value) {
            field = value
            invalidate()
            invalidateOutline()
        }

    /** 当前可见宽度（px）；小于 0 表示完整显示 */
    var visibleWidth: Float = -1f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
            invalidateOutline()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    init {
        setWillNotDraw(false)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val w = effectiveWidth().toInt()
                if (w > 0 && height > 0) {
                    outline.setRoundRect(0, 0, w, height, cornerRadius)
                }
            }
        }
    }

    private fun effectiveWidth(): Float {
        val vw = visibleWidth
        return if (vw >= 0f && vw < width.toFloat()) vw else width.toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val w = effectiveWidth()
        if (w <= 0f) return
        paint.color = bgColor
        rect.set(0f, 0f, w, height.toFloat())
        path.reset()
        path.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.drawPath(path, paint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = effectiveWidth()
        if (w < width.toFloat()) {
            canvas.save()
            rect.set(0f, 0f, w, height.toFloat())
            path.reset()
            path.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(path)
            super.dispatchDraw(canvas)
            canvas.restore()
        } else {
            super.dispatchDraw(canvas)
        }
    }
}
