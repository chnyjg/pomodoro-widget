package com.example.pomodoro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout

/**
 * 便签纸卡片：自绘圆角矩形背景，支持从右侧动态裁剪（visibleWidth），
 * 左滑时在可见区域右边缘画一个卷起的纸卷（rollFraction 0~1），模拟纸从右侧卷起。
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
            if (value < 0f) rollFraction = 0f
            invalidate()
            invalidateOutline()
        }

    /** 纸卷卷起程度 0~1（0 不卷，1 完全卷起露出删除键） */
    var rollFraction: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field == v) return
            field = v
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rollPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rollShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val rollRect = RectF()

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

    private fun buildRoundRect(w: Float) {
        rect.set(0f, 0f, w, height.toFloat())
        path.reset()
        path.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val w = effectiveWidth()
        if (w <= 0f) return
        paint.color = bgColor
        buildRoundRect(w)
        canvas.drawPath(path, paint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = effectiveWidth()
        if (w < width.toFloat()) {
            canvas.save()
            buildRoundRect(w)
            canvas.clipPath(path)
            super.dispatchDraw(canvas)
            drawRoll(canvas, w)
            canvas.restore()
        } else {
            super.dispatchDraw(canvas)
        }
    }

    /** 在可见区域右边缘画卷起的纸卷：哑光圆柱侧壁 + 上下椭圆端面（卷口纸层）+ 滚动纤维纹理 + 左侧投影 */
    private fun drawRoll(canvas: Canvas, w: Float) {
        val f = rollFraction
        if (f <= 0.01f || w <= 0f) return
        val h = height.toFloat()
        if (h <= 0f) return
        val rollW = 22f * density * f
        val shadowW = 11f * density * f
        val left = (w - rollW).coerceAtLeast(0f)

        // 卷起部分投在纸面上的阴影（左侧）
        rollShadowPaint.shader = LinearGradient(
            left - shadowW, 0f, left, 0f,
            0x00000000, 0x3A000000, Shader.TileMode.CLAMP
        )
        canvas.drawRect(left - shadowW, 0f, left, h, rollShadowPaint)

        val rx = rollW / 2f
        val ry = (rollW * 0.24f).coerceAtMost(h * 0.2f)
        val dark = blend(bgColor, 0xFF000000.toInt(), 0.17f)
        val mid = blend(bgColor, 0xFF000000.toInt(), 0.02f)
        val dark2 = blend(bgColor, 0xFF000000.toInt(), 0.21f)

        // 圆柱侧壁：横向暗-中-暗渐变（哑光，无白色高光）
        rollPaint.shader = LinearGradient(
            left, 0f, w, 0f,
            intArrayOf(dark, mid, mid, dark2),
            floatArrayOf(0f, 0.36f, 0.64f, 1f),
            Shader.TileMode.CLAMP
        )
        rollPaint.style = Paint.Style.FILL
        canvas.drawRect(left, ry, w, h - ry, rollPaint)
        rollPaint.shader = null

        // 纸张纤维纹理：随卷起进度滚动，像纸在卷动
        rollPaint.style = Paint.Style.STROKE
        rollPaint.strokeWidth = 1f * density
        rollPaint.color = blend(bgColor, 0xFF000000.toInt(), 0.06f)
        val step = 5f * density
        val scroll = (f * step * 3f) % step
        var y = ry + scroll
        var i = (scroll / step).toInt()
        while (y < h - ry) {
            val frac = ((i * 37) % 11) / 11f
            val startFrac = 0.10f + 0.22f * frac
            val endFrac = 0.68f + 0.22f * (((i * 53) % 7) / 7f)
            canvas.drawLine(
                left + rollW * startFrac, y,
                left + rollW * endFrac, y,
                rollPaint
            )
            y += step
            i++
        }

        // 上下椭圆端面（卷口横截面）：填充略暗 + 轮廓线 + 内圈纸层
        val faceColor = blend(bgColor, 0xFF000000.toInt(), 0.10f)
        val faceEdge = blend(bgColor, 0xFF000000.toInt(), 0.22f)
        val innerEdge = blend(bgColor, 0xFF000000.toInt(), 0.15f)
        for (top in booleanArrayOf(true, false)) {
            val topY = if (top) 0f else h - ry * 2f
            rollRect.set(left, topY, w, topY + ry * 2f)
            rollPaint.style = Paint.Style.FILL
            rollPaint.color = faceColor
            canvas.drawOval(rollRect, rollPaint)
            rollPaint.style = Paint.Style.STROKE
            rollPaint.strokeWidth = 1f * density
            rollPaint.color = faceEdge
            canvas.drawOval(rollRect, rollPaint)
            // 内圈：卷起来的纸层
            rollRect.inset(rx * 0.42f, ry * 0.42f)
            rollPaint.color = innerEdge
            canvas.drawOval(rollRect, rollPaint)
        }

        // 左侧卷口厚度线
        rollPaint.color = blend(bgColor, 0xFF000000.toInt(), 0.13f)
        canvas.drawLine(left + rx * 0.9f, ry, left + rx * 0.9f, h - ry, rollPaint)
        rollPaint.style = Paint.Style.FILL
    }

    private fun blend(c: Int, o: Int, f: Float): Int {
        val r = (Color.red(c) + (Color.red(o) - Color.red(c)) * f).toInt().coerceIn(0, 255)
        val g = (Color.green(c) + (Color.green(o) - Color.green(c)) * f).toInt().coerceIn(0, 255)
        val b = (Color.blue(c) + (Color.blue(o) - Color.blue(c)) * f).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
