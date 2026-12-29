package com.example.pomodoro

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 紧凑大字滚轮：行高固定（不随控件高度拉大），整块区域可上下滑动，
 * 松手吸附到整数行，点某一行可直接跳到该值。不弹键盘。
 */
class WheelPicker @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var minValue = 0
    var maxValue = 999
    var value = 0
        private set
    var unit = ""
        set(v) { field = v; invalidate() }
    var onValueChanged: ((Int) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val rowHeight = 58f * density
    private var offset = 0f                 // 浮点当前值（滑动过程中可带小数）
    private var lastY = 0f
    private var downY = 0f
    private var animator: ValueAnimator? = null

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
            textPaint.textSize = (if (isCenter) 34f else 28f) * density
            textPaint.isFakeBoldText = isCenter
            textPaint.color = when {
                isCenter -> 0xFF1B5E20.toInt()
                dist < 1.5f -> 0xFF555555.toInt()
                else -> 0xFFAAAAAA.toInt()
            }
            val fm = textPaint.fontMetrics
            canvas.drawText("$i $unit", w / 2f, y - (fm.top + fm.bottom) / 2f, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                lastY = event.y
                downY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                offset = (offset - (event.y - lastY) / rowHeight)
                    .coerceIn(minValue.toFloat(), maxValue.toFloat())
                lastY = event.y
                val cur = offset.roundToInt().coerceIn(minValue, maxValue)
                if (cur != value) {
                    value = cur
                    onValueChanged?.invoke(value)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val target = if (event.actionMasked == MotionEvent.ACTION_UP && abs(event.y - downY) < 8f) {
                    // 轻点某一行：直接跳到该数字（越靠上数字越大）
                    (offset + (height / 2f - event.y) / rowHeight).roundToInt()
                        .coerceIn(minValue, maxValue)
                } else {
                    offset.roundToInt().coerceIn(minValue, maxValue)
                }
                snapTo(target)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun snapTo(target: Int) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(offset, target.toFloat()).apply {
            duration = 140
            addUpdateListener { offset = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    offset = target.toFloat()
                    if (value != target) {
                        value = target
                        onValueChanged?.invoke(value)
                    }
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
