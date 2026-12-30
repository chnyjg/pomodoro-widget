package com.example.pomodoro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout

/**
 * 便签页「左标签列 + 右输入区」容器。
 * 选中标签与输入区是同一平面的一整块：在这里统一给它们的联合轮廓画一层外阴影，
 * 这样接缝处不会出现两块各自投影叠出来的暗缝，只在整个块的外圈有阴影。
 * setShadowLayer 对 path 的硬件加速支持从 Android 9（API 28）起，低版本设备不显示阴影。
 */
class NotesRowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var tagView: View? = null      // 选中的标签（长按删除/无选中时为 null，不画阴影）
    var editorView: View? = null   // 右侧输入区
    var fillColor: Int = 0         // 选中块底色（与标签/输入区一致）

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tagPath = Path()
    private val editorPath = Path()
    private val unionPath = Path()
    private val tagRect = RectF()
    private val editorRect = RectF()

    fun setShadowTargets(tag: View?, editor: View?, fill: Int) {
        tagView = tag
        editorView = editor
        fillColor = fill
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        // 先画子视图（标签、输入区），再把阴影画在它们上方、只落在选中块之外：
        // 这样未选中的标签会被选中块投下的阴影压暗，选中标签与输入区内部保持干净，
        // 形成「选中标签 + 输入区」浮在未选中标签之上的层次。
        super.dispatchDraw(canvas)
        drawUnionShadow(canvas)
    }

    private fun drawUnionShadow(canvas: Canvas) {
        if (Build.VERSION.SDK_INT < 28) return
        val tag = tagView ?: return
        val ed = editorView ?: return
        if (tag.width <= 0 || tag.height <= 0 || ed.width <= 0 || ed.height <= 0) return
        val selfLoc = IntArray(2)
        getLocationInWindow(selfLoc)
        val tagLoc = IntArray(2)
        tag.getLocationInWindow(tagLoc)
        val edLoc = IntArray(2)
        ed.getLocationInWindow(edLoc)
        val tx = (tagLoc[0] - selfLoc[0]).toFloat()
        val ty = (tagLoc[1] - selfLoc[1]).toFloat()
        val tw = tag.width.toFloat()
        val th = tag.height.toFloat()
        val ex = (edLoc[0] - selfLoc[0]).toFloat()
        val ey = (edLoc[1] - selfLoc[1]).toFloat()
        val ew = ed.width.toFloat()
        val eh = ed.height.toFloat()
        val d = resources.displayMetrics.density

        // 标签：左半圆 + 右半方形（与 NoteTagDrawable 同形状）
        val r = th / 2f
        tagPath.reset()
        tagPath.moveTo(tx + r, ty)
        tagPath.lineTo(tx + tw, ty)
        tagPath.lineTo(tx + tw, ty + th)
        tagPath.lineTo(tx + r, ty + th)
        tagRect.set(tx, ty, tx + 2f * r, ty + th)
        tagPath.arcTo(tagRect, 90f, 180f, false)
        tagPath.close()

        // 输入区：左两角直角，右两角 8dp 圆角
        val er = 8f * d
        editorPath.reset()
        editorRect.set(ex, ey, ex + ew, ey + eh)
        editorPath.addRoundRect(
            editorRect,
            floatArrayOf(0f, 0f, er, er, er, er, 0f, 0f),
            Path.Direction.CW
        )

        unionPath.reset()
        unionPath.op(tagPath, editorPath, Path.Op.UNION)

        paint.color = fillColor
        paint.setShadowLayer(6f * d, 0f, 2f * d, 0x38000000)
        // 挖掉选中块自身（标签 + 输入区），阴影只画在它外圈：未选中标签、白色背景上
        canvas.save()
        @Suppress("DEPRECATION")
        canvas.clipPath(unionPath, android.graphics.Region.Op.DIFFERENCE)
        canvas.drawPath(unionPath, paint)
        canvas.restore()
        paint.clearShadowLayer()
    }
}
