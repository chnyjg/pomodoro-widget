package com.example.pomodoro

import android.graphics.Paint
import android.text.style.LineHeightSpan

/**
 * 段间距：挂在段尾的换行符所在行上，只增加该行下方的额外空白，
 * 从而拉大段与段之间的距离，不影响同一段内部的行距。
 */
class ParaGapSpan(private val extraPx: Int) : LineHeightSpan {
    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: Paint.FontMetricsInt
    ) {
        fm.descent += extraPx
    }
}
