package com.example.pomodoro

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.view.animation.DecelerateInterpolator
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
    private var unrollAnimator: ValueAnimator? = null

    /** 松手回弹：把卷起的纸卷在 duration 毫秒内平滑展开回完整便签 */
    fun animateUnroll(duration: Long = 180L, onEnd: (() -> Unit)? = null) {
        val startW = effectiveWidth()
        val startF = rollFraction
        if (startW >= width.toFloat() && startF <= 0f) {
            onEnd?.invoke()
            return
        }
        unrollAnimator?.cancel()
        val fullW = width.toFloat()
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = duration
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener { a ->
            val t = a.animatedValue as Float
            visibleWidth = startW + (fullW - startW) * t
            rollFraction = startF * (1f - t)
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (unrollAnimator === anim) {
                    unrollAnimator = null
                    visibleWidth = -1f
                    rollFraction = 0f
                    onEnd?.invoke()
                }
            }
        })
        unrollAnimator = anim
        anim.start()
    }

    /** 取消展开动画（手指再次左滑时立即跟随） */
    fun cancelUnroll() {
        unrollAnimator?.cancel()
        unrollAnimator = null
    }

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
            // 文字按卡片圆角裁剪
            canvas.save()
            buildRoundRect(w)
            canvas.clipPath(path)
            super.dispatchDraw(canvas)
            canvas.restore()
            // 纸卷整高直角覆盖在右边缘：卷起后高度与纸同高，右上/右下不再有圆角
            drawRoll(canvas, w)
        } else {
            super.dispatchDraw(canvas)
        }
    }

    /** 在可见区域右边缘画卷起的纸卷：整高圆柱侧壁（平视看不到上下端面）+ 滚动纤维纹理；光从上方打来，阴影只藏在卷筒下部 */
    private fun drawRoll(canvas: Canvas, w: Float) {
        val f = rollFraction
        if (f <= 0.01f || w <= 0f) return
        val h = height.toFloat()
        if (h <= 0f) return
        val rollW = 22f * density * f
        val left = (w - rollW).coerceAtLeast(0f)

        val dark = blend(bgColor, 0xFF000000.toInt(), 0.17f)
        val mid = blend(bgColor, 0xFF000000.toInt(), 0.02f)
        val dark2 = blend(bgColor, 0xFF000000.toInt(), 0.21f)

        // 圆柱侧壁：整高横向暗-中-暗渐变（哑光，无白色高光；不画端面椭圆，避免露出卡片底色的小三角）
        rollPaint.shader = LinearGradient(
            left, 0f, w, 0f,
            intArrayOf(dark, mid, mid, dark2),
            floatArrayOf(0f, 0.36f, 0.64f, 1f),
            Shader.TileMode.CLAMP
        )
        rollPaint.style = Paint.Style.FILL
        canvas.drawRect(left, 0f, w, h, rollPaint)
        rollPaint.shader = null

        // 纸张纤维纹理：随卷起进度滚动，像纸在卷动
        rollPaint.style = Paint.Style.STROKE
        rollPaint.strokeWidth = 1f * density
        rollPaint.color = blend(bgColor, 0xFF000000.toInt(), 0.06f)
        val step = 5f * density
        val scroll = (f * step * 3f) % step
        var y = scroll
        var i = 0
        while (y < h) {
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

        // 阴影藏在卷筒下部：仅底部一小段很淡的渐暗，不要明显发黑
        val bottomShadow = (8f * density).coerceAtMost(h * 0.25f)
        rollShadowPaint.shader = LinearGradient(
            0f, h - bottomShadow, 0f, h,
            0x00000000, 0x1E000000, Shader.TileMode.CLAMP
        )
        canvas.drawRect(left, h - bottomShadow, w, h, rollShadowPaint)

        // 左侧卷口厚度线
        val rx = rollW / 2f
        rollPaint.color = blend(bgColor, 0xFF000000.toInt(), 0.13f)
        canvas.drawLine(left + rx * 0.9f, 0f, left + rx * 0.9f, h, rollPaint)
        rollPaint.style = Paint.Style.FILL
    }

    private fun blend(c: Int, o: Int, f: Float): Int {
        val r = (Color.red(c) + (Color.red(o) - Color.red(c)) * f).toInt().coerceIn(0, 255)
        val g = (Color.green(c) + (Color.green(o) - Color.green(c)) * f).toInt().coerceIn(0, 255)
        val b = (Color.blue(c) + (Color.blue(o) - Color.blue(c)) * f).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
