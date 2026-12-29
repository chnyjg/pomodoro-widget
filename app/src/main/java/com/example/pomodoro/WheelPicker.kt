package com.example.pomodoro

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 紧凑大字滚轮（类 iOS 时钟手感）：
 * - 行高固定紧凑，不随控件高度拉大
 * - 整块区域可上下滑动，松手后有惯性继续滑一段，再吸附到整数行
 * - 离中心越远的数字越小越扁越淡（滚筒透视感）
 * - 轻点某一行可直接跳到该值
 */
class WheelPicker @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var minValue = 0
    var maxValue = 999
    var step = 1                           // 每格增量：秒轮可设 5，显示 0/5/10…55
    var value = 0
        private set
    var unit = ""
        set(v) { field = v; invalidate() }
    var onValueChanged: ((Int) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val rowHeight = 46f * density
    private var offset = 0f                 // 浮点当前值（滑动过程中可带小数）
    private var lastY = 0f
    private var downY = 0f
    private var animator: ValueAnimator? = null

    private val scroller = OverScroller(context)
    private val velocityTracker = VelocityTracker.obtain()
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private var flingStartOffset = 0f

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4CAF50.toInt()
        strokeWidth = 2f * density
    }
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE8F5E9.toInt() }

    init { isClickable = true }

    /** 供切换动作时恢复已填值，notify=false 避免误触发当前动作之外的回调 */
    fun setValue(v: Int, notify: Boolean = false) {
        val target = v.coerceIn(minValue, maxValue)
        animator?.cancel()
        scroller.forceFinished(true)
        removeCallbacks(flingRunnable)
        offset = target.toFloat()
        val changed = value != target
        value = target
        if (changed && notify) onValueChanged?.invoke(value)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cy = h / 2f
        val halfH = h / 2f
        val halfRow = rowHeight / 2f

        // 中间选中带 + 上下分隔线
        canvas.drawRect(0f, cy - halfRow, w, cy + halfRow, bandPaint)
        canvas.drawLine(0f, cy - halfRow, w, cy - halfRow, linePaint)
        canvas.drawLine(0f, cy + halfRow, w, cy + halfRow, linePaint)

        val center = offset.roundToInt()
        val visible = ceil(h / rowHeight).toInt() / 2 + 2
        for (i in (center - visible)..(center + visible)) {
            if (i < minValue || i > maxValue) continue
            val y = cy + (i - offset) * rowHeight
            if (y < -rowHeight || y > h + rowHeight) continue
            val dist = abs(i - offset)
            val isCenter = dist < 0.5f
            textPaint.textSize = (if (isCenter) 32f else 25f) * density
            textPaint.isFakeBoldText = isCenter

            // 离中心越远：越淡 + 垂直方向越压扁（滚筒透视）
            val t = (abs(y - cy) / halfH).coerceIn(0f, 1f)
            val base = when {
                isCenter -> 0xFF1B5E20.toInt()
                dist < 1.5f -> 0xFF444444.toInt()
                else -> 0xFF666666.toInt()
            }
            val alpha = (255 * (1f - 0.62f * t)).toInt().coerceIn(70, 255)
            textPaint.color = (base and 0x00FFFFFF) or (alpha shl 24)

            val sy = 1f - 0.50f * t * t
            val sx = 1f - 0.28f * t * t
            val fm = textPaint.fontMetrics
            canvas.save()
            canvas.scale(sx, sy, w / 2f, y)
            canvas.drawText("${i * step} $unit", w / 2f, y - (fm.top + fm.bottom) / 2f, textPaint)
            canvas.restore()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                scroller.forceFinished(true)
                removeCallbacks(flingRunnable)
                lastY = event.y
                downY = event.y
                velocityTracker.clear()
                velocityTracker.addMovement(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker.addMovement(event)
                offset = (offset - (event.y - lastY) / rowHeight)
                    .coerceIn(minValue.toFloat(), maxValue.toFloat())
                lastY = event.y
                updateValueFromOffset()
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker.addMovement(event)
                velocityTracker.computeCurrentVelocity(1000)
                val vy = velocityTracker.yVelocity   // px/s，手指上滑为负
                if (abs(event.y - downY) < 8f) {
                    // 轻点某一行：直接跳到该数字（越靠上数字越大）
                    val target = (offset + (height / 2f - event.y) / rowHeight).roundToInt()
                        .coerceIn(minValue, maxValue)
                    snapTo(target)
                } else if (abs(vy) > minFlingVelocity) {
                    // 惯性：松手后按速度继续滑一段（封顶避免一滑飞太远，约再走 1~3 格）
                    val maxV = rowHeight * 6f
                    val v = vy.coerceIn(-maxV, maxV)
                    flingStartOffset = offset
                    scroller.fling(0, 0, 0, v.roundToInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
                    postOnAnimation(flingRunnable)
                } else {
                    snapTo(offset.roundToInt().coerceIn(minValue, maxValue))
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                snapTo(offset.roundToInt().coerceIn(minValue, maxValue))
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (scroller.computeScrollOffset()) {
                val raw = flingStartOffset - scroller.currY / rowHeight
                if (raw < minValue - 0.5f || raw > maxValue + 0.5f) {
                    // 撞到边界：立即停并吸附
                    scroller.forceFinished(true)
                    snapTo(raw.roundToInt().coerceIn(minValue, maxValue))
                    return
                }
                offset = raw.coerceIn(minValue.toFloat(), maxValue.toFloat())
                updateValueFromOffset()
                invalidate()
                postOnAnimation(this)
            } else {
                snapTo(offset.roundToInt().coerceIn(minValue, maxValue))
            }
        }
    }

    private fun updateValueFromOffset() {
        val cur = offset.roundToInt().coerceIn(minValue, maxValue)
        if (cur != value) {
            value = cur
            onValueChanged?.invoke(value)
        }
    }

    private fun snapTo(target: Int) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(offset, target.toFloat()).apply {
            duration = 140
            addUpdateListener { offset = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    offset = target.toFloat()
                    updateValueFromOffset()
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        scroller.forceFinished(true)
        removeCallbacks(flingRunnable)
        super.onDetachedFromWindow()
    }
}
