package com.example.pomodoro

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StrikethroughSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 便签页：一叠彩色便签纸。
 * - 进入即一张纸，高度约页面 1/3，输入越多纸越长；
 * - 回车换行会在下方生成一张新纸（颜色与上一张不同）；
 * - 长按纸可上下拖动换位，长按后左滑露出红色删除键，删除整张纸。
 */
class NotesController(
    private val act: AppCompatActivity,
    private val prefs: SharedPreferences,
    private val root: FrameLayout
) {
    private val scroll: ScrollView = root.findViewById(R.id.notes_scroll)
    private val stack: LinearLayout = root.findViewById(R.id.notes_stack)
    private val overlay: FrameLayout = root.findViewById(R.id.notes_overlay)

    // 便签纸配色：高亮浅色低饱和
    private val palette = intArrayOf(
        0xFFFFEBEE.toInt(), 0xFFE8F5E9.toInt(), 0xFFFFF3E0.toInt(),
        0xFFE3F2FD.toInt(), 0xFFF3E5F5.toInt()
    )

    private var items = mutableListOf<NoteItem>()
    private val cardById = HashMap<Long, FrameLayout>()
    private val editById = HashMap<Long, EditText>()
    private var deleteBtn: TextView? = null
    private var suppress = false
    private var idSeq = System.currentTimeMillis()

    // 拖动 / 左滑删除状态
    private var dragging = false
    private var dragMode = MODE_NONE      // 本次触摸锁定的手势类型，抬手前不允许切换
    private var armedDelete = false
    private var pendingDelete = false
    private var longPress: Runnable? = null
    private var dragCard: FrameLayout? = null
    private var dragEdit: EditText? = null
    private var dragId = 0L
    private var downX = 0f
    private var downY = 0f
    private var downSelStart = 0
    private var downSelEnd = 0
    private var lockedY = 0f
    private var touchMoved = false
    private var swallowTouch = false   // 点击恢复删除键时作废本次触摸，避免对已移除的旧卡片继续处理
    private var pendingCardId = 0L
    private var lastTargetIndex = -1
    private val shiftDelta = HashMap<Long, Float>()   // 拖动时其他纸让位的位移（便签 id -> 位移）

    init {
        root.isFocusableInTouchMode = true
        root.isClickable = true
        root.setOnClickListener { cancelPendingDelete() }
        stack.setOnClickListener { cancelPendingDelete() }
        // 删除键待点状态：点空白、滚动页面都取消，避免按钮残留或错位
        scroll.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && pendingDelete) {
                cancelPendingDelete()
            }
            false
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (pendingDelete) cancelPendingDelete()
        }
        loadAndMigrate()
        buildDeleteButton()
    }

    private fun dp(v: Int): Int = (v * act.resources.displayMetrics.density).toInt()

    /** 左滑删除：最多裁掉卡片右侧这么宽，卷到头后卷筒与删除键之间留出空隙 */
    private fun deleteCutMax(): Int = dp(100)

    /** 删除键左边缘距卡片右边缘的距离（固定位置，不随裁剪量移动） */
    private fun deleteBtnLeftMargin(): Int = dp(76)

    /** 便签纸高度按行数动态设定：空纸 3 行；有文字时 = 文字行数 + 1 行 */
    private fun updateEditHeight(edit: EditText) {
        val lh = edit.lineHeight.coerceAtLeast(1)
        val lines = if (edit.text.isEmpty()) 3 else maxOf(2, edit.lineCount + 1)
        val target = lines * lh
        if (edit.minimumHeight != target) edit.minimumHeight = target
    }

    private fun newId(): Long {
        idSeq++
        while (items.any { it.id == idSeq }) idSeq++
        return idSeq
    }

    /** 重排 ts，使保存顺序与界面顺序一致（NoteStore.load 按 ts 排序） */
    private fun normalizeOrder() {
        val base = 1_700_000_000_000L
        for (i in items.indices) {
            items[i] = items[i].copy(ts = base + i)
        }
    }

    private fun nextColor(color: Int): Int = (color + 1) % palette.size

    /** 载入数据；没有便签时补一张空白纸 */
    private fun loadAndMigrate() {
        items = NoteStore.load(prefs)
        if (items.isEmpty()) {
            items.add(NoteItem(System.currentTimeMillis(), "", System.currentTimeMillis(), 0))
            NoteStore.save(prefs, items)
        }
    }

    private fun buildDeleteButton() {
        val btn = TextView(act).apply {
            text = "删除"
            textSize = 14f
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFFE53935.toInt())
                cornerRadius = dp(8).toFloat()
            }
            visibility = View.GONE
            setOnClickListener { deletePaper(dragId) }
        }
        overlay.addView(btn, FrameLayout.LayoutParams(dp(60), dp(40)))
        deleteBtn = btn
    }

    /** 切到便签标签页时调用 */
    fun show() {
        cancelPendingDelete()
        commit()
        loadAndMigrate()
        renderAll()
        root.requestFocus()
    }

    /** 邮箱备份补回后刷新 */
    fun reload() {
        cancelPendingDelete()
        loadAndMigrate()
        renderAll()
    }

    /** 把当前所有编辑框内容写回并落盘（切标签、离开页面时调用） */
    fun commit() {
        if (suppress) return
        for (item in items) {
            val e = editById[item.id] ?: continue
            updateItemText(item.id, e.text.toString())
        }
    }

    private fun renderAll() {
        stack.removeAllViews()
        cardById.clear()
        editById.clear()
        hideDeleteButton()
        for (item in items) {
            val card = buildCard(item)
            stack.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) })
        }
    }

    private fun buildCard(item: NoteItem): FrameLayout {
        val color = palette[item.color.mod(palette.size)]
        val card = NoteCardView(act).apply {
            bgColor = color
            cornerRadius = dp(8).toFloat()
            elevation = dp(3).toFloat()
            clipToPadding = false
            clipChildren = false
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val edit = EditText(act).apply {
            background = null
            setPadding(0, 0, 0, 0)
            textSize = 16f
            setTextColor(0xFF1A1A1A.toInt())
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setLineSpacing(dp(5).toFloat(), 1f)
            isLongClickable = false
            setTextIsSelectable(false)
            setHorizontallyScrolling(false)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            includeFontPadding = true
        }
        suppress = true
        edit.setText(item.text)
        applyTodoSpans(edit.text, edit)
        suppress = false
        updateEditHeight(edit)
        // 换行后行数变化，重新按「文字行数 + 1 行」调整纸张高度
        edit.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateEditHeight(edit) }

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (suppress) return
                // 连续两个换行（空行后再回车）才拆出新便签纸；单个回车只在当前纸内换行
                if (s.contains("\n\n")) {
                    splitOnBlankLine(item.id, edit, s)
                    return
                }
                applyTodoSpans(s, edit)
                updateItemText(item.id, s.toString())
                edit.post { updateEditHeight(edit) }
            }
        })
        edit.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DEL &&
                edit.text.isEmpty() && edit.selectionStart == 0 && edit.selectionEnd == 0
            ) {
                mergeWithPrevious(item.id)
                true
            } else false
        }
        edit.setOnTouchListener { v, ev -> onEditTouch(card, edit, item.id, v, ev) }
        // 删除键待点时，卡片位置/高度若因布局变化而改变，按钮跟着重新定位
        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (pendingDelete && pendingCardId == item.id) {
                if ((card as? NoteCardView)?.visibleWidth?.let { it >= 0f } == true) {
                    applyDeleteClip(card, deleteCutMax().toFloat())
                }
                positionDeleteButton(card)
            }
        }
        card.addView(edit, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        cardById[item.id] = card
        editById[item.id] = edit
        return card
    }

    private fun updateItemText(id: Long, text: String) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return
        if (items[idx].text == text) return
        items[idx] = items[idx].copy(text = text)
        NoteStore.save(prefs, items)
    }

    /** 连续两个换行：前面的内容留在本纸（去掉末尾空行），后面的内容放进下方新纸，颜色与上一张不同 */
    private fun splitOnBlankLine(itemId: Long, edit: EditText, s: Editable) {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx < 0) return
        val str = s.toString()
        val cut = str.indexOf("\n\n")
        if (cut < 0) return
        val before = str.substring(0, cut)
        val rest = str.substring(cut + 2)

        suppress = true
        s.replace(0, s.length, before)
        suppress = false
        applyTodoSpans(s, edit)
        updateEditHeight(edit)
        items[idx] = items[idx].copy(text = before)

        val afterParts = if (rest.isEmpty()) listOf("") else rest.split("\n\n")
        var insertAt = idx + 1
        var lastColor = items[idx].color
        val newIds = ArrayList<Long>()
        for (p in afterParts) {
            val nc = nextColor(lastColor)
            val nid = newId()
            items.add(insertAt, NoteItem(nid, p, System.currentTimeMillis(), nc))
            insertAt++
            lastColor = nc
            newIds.add(nid)
        }
        normalizeOrder()
        NoteStore.save(prefs, items)
        renderAll()
        val focusId = newIds.lastOrNull() ?: items.getOrNull(insertAt)?.id ?: return
        val pos = if (newIds.size > 1) (editById[focusId]?.text?.length ?: 0) else 0
        focusEdit(focusId, pos)
    }

    /** 空白纸开头按退格：并回上一张纸的末尾 */
    private fun mergeWithPrevious(id: Long) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx <= 0) return
        val prev = items[idx - 1]
        val cur = items[idx]
        if (cur.text.isNotEmpty()) return
        items.removeAt(idx)
        normalizeOrder()
        NoteStore.save(prefs, items)
        renderAll()
        focusEdit(prev.id, prev.text.length)
    }

    private fun focusEdit(id: Long, pos: Int) {
        val e = editById[id] ?: return
        e.requestFocus()
        e.setSelection(pos.coerceIn(0, e.text.length))
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
        val c = cardById[id]
        if (c != null) scroll.post { scroll.smoothScrollTo(0, (c.top - dp(12)).coerceAtLeast(0)) }
    }

    // ---------------- 触摸：长按拖动 / 左滑删除 / 点复选框 ----------------

    private fun onEditTouch(card: FrameLayout, edit: EditText, id: Long, v: View, ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (pendingDelete) {
                    // 恢复原状会重建整叠便签，本次触摸的旧视图已脱离窗口；后续 MOVE/UP 一律忽略
                    cancelPendingDelete()
                    swallowTouch = true
                    return true
                }
                swallowTouch = false
                dragging = false
                armedDelete = false
                touchMoved = false
                downX = ev.rawX
                downY = ev.rawY
                downSelStart = edit.selectionStart.coerceAtLeast(0)
                downSelEnd = edit.selectionEnd.coerceAtLeast(0)
                longPress?.let { edit.removeCallbacks(it) }
                val r = Runnable {
                    if (!touchMoved && !dragging) {
                        edit.cancelLongPress()
                        startDrag(card, edit, id)
                    }
                }
                longPress = r
                edit.postDelayed(r, 360)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (swallowTouch) return true
                if (dragging) {
                    handleDrag(ev)
                    return true
                }
                if (!touchMoved) {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    val slop = dp(8).toFloat()
                    if (dx * dx + dy * dy > slop * slop) {
                        touchMoved = true
                        longPress?.let { edit.removeCallbacks(it) }
                    }
                }
                // 不必长按：按住便签条直接向左滑，即露出删除键
                if (touchMoved) {
                    if (!card.isAttachedToWindow) return true
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (dx < -dp(28) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f) {
                        edit.cancelLongPress()
                        longPress?.let { edit.removeCallbacks(it) }
                        // 还原系统可能被拖动过的光标位置
                        val len = edit.text.length
                        edit.setSelection(
                            downSelStart.coerceIn(0, len), downSelEnd.coerceIn(0, len)
                        )
                        startDrag(card, edit, id, lift = false)
                        armedDelete = true
                        lockedY = 0f
                        showDeleteButton()
                        handleDrag(ev)
                        return true
                    }
                }
                return false
            }
            MotionEvent.ACTION_UP -> {
                longPress?.let { edit.removeCallbacks(it) }
                if (swallowTouch) {
                    swallowTouch = false
                    return true
                }
                if (dragging) {
                    finishDrag()
                    return true
                }
                if (!touchMoved && !pendingDelete) {
                    if (handleCheckboxTap(edit, ev)) return true
                }
                return false
            }
            MotionEvent.ACTION_CANCEL -> {
                longPress?.let { edit.removeCallbacks(it) }
                if (swallowTouch) {
                    swallowTouch = false
                    return true
                }
                if (dragging) finishDrag()
                return false
            }
        }
        return false
    }

    private fun startDrag(card: FrameLayout, edit: EditText, id: Long, lift: Boolean = true) {
        dragging = true
        // 长按拖动与左滑卷纸是两种互斥手势：一旦进入其中一种，本次触摸不再切换
        dragMode = if (lift) MODE_REORDER else MODE_SWIPE
        armedDelete = false
        pendingDelete = false
        pendingCardId = 0L
        hideDeleteButton()
        dragCard = card
        dragEdit = edit
        dragId = id
        lockedY = 0f
        lastTargetIndex = items.indexOfFirst { it.id == id }
        shiftDelta.clear()
        edit.isPressed = false
        edit.parent?.requestDisallowInterceptTouchEvent(true)
        // 只有长按「拿起」拖动才抬高层级（阴影变浓）；左滑卷纸保持原阴影
        if (lift) {
            card.translationZ = dp(10).toFloat()
            card.animate().scaleX(1.02f).scaleY(1.02f).setDuration(100).start()
        }
    }

    private fun handleDrag(ev: MotionEvent) {
        val card = dragCard ?: return
        if (!card.isAttachedToWindow) {
            resetDragState()
            return
        }
        val dx = ev.rawX - downX
        val dy = ev.rawY - downY
        if (dragMode == MODE_SWIPE) {
            // 左滑卷纸：本次触摸只处理水平方向，上下位移一律忽略
            val threshold = dp(28).toFloat()
            if (dx < -threshold) {
                if (!armedDelete) {
                    armedDelete = true
                    showDeleteButton()
                }
                // 纸的左端和上下位置不动，只从右端裁掉刚好露出删除键的宽度
                card.translationY = 0f
                applyDeleteClip(card, (-dx - threshold).coerceIn(0f, deleteCutMax().toFloat()))
                positionDeleteButton(card)
            } else {
                if (armedDelete) {
                    armedDelete = false
                    hideDeleteButton()
                    // 往右拉回：卷起的纸卷平滑展开（短缓动），不再瞬间复原
                    (card as? NoteCardView)?.animateUnroll(200)
                }
            }
            return
        }
        // 长按拖动（MODE_REORDER）：只处理上下移动与让位，横向位移不触发卷纸
        card.translationY = dy
        // 其他便签纸自动让位：在目标位置空出一块空间，提示可以松手放下
        shiftOthers(targetIndexFor(card))
    }

    /** 从卡片右侧裁掉 cut 像素：卡片自绘圆角矩形，左右两端都保持圆角，文字位置不变（左侧内边距不变） */
    private fun applyDeleteClip(card: FrameLayout, cut: Float) {
        val visibleW = (card.width - cut).coerceAtLeast(dp(24).toFloat())
        val nc = card as? NoteCardView ?: return
        nc.cancelUnroll()
        nc.visibleWidth = visibleW
        nc.rollFraction = (cut / deleteCutMax()).coerceIn(0f, 1f)
    }

    /** 拖动时其他便签纸让位：空出 targetIndex 处的插入位置（动画平滑过渡） */
    private fun shiftOthers(targetIndex: Int) {
        if (targetIndex == lastTargetIndex) return
        lastTargetIndex = targetIndex
        val from = items.indexOfFirst { it.id == dragId }
        if (from < 0) return
        val shift = ((dragCard?.height ?: 0) + dp(14)).toFloat()
        val others = items.filter { it.id != dragId }
        for ((i, item) in others.withIndex()) {
            val other = cardById[item.id] ?: continue
            val delta = when {
                i < from && i >= targetIndex -> shift
                i >= from && i < targetIndex -> -shift
                else -> 0f
            }
            shiftDelta[item.id] = delta
            other.animate().translationY(delta).setDuration(140).start()
        }
    }

    /** 其他便签纸回到原位（进入左滑删除时用） */
    private fun resetOthersShift() {
        lastTargetIndex = items.indexOfFirst { it.id == dragId }
        for ((id, delta) in shiftDelta) {
            if (delta != 0f) {
                cardById[id]?.animate()?.translationY(0f)?.setDuration(140)?.start()
            }
        }
        shiftDelta.clear()
    }

    private fun showDeleteButton() {
        deleteBtn?.visibility = View.VISIBLE
    }

    private fun hideDeleteButton() {
        deleteBtn?.let {
            it.visibility = View.GONE
            it.clipBounds = null
        }
    }

    private fun positionDeleteButton(card: FrameLayout) {
        val btn = deleteBtn ?: return
        if (!card.isAttachedToWindow) {
            hideDeleteButton()
            return
        }
        val cardLoc = IntArray(2)
        card.getLocationInWindow(cardLoc)
        val rootLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        val bw = dp(60)
        val bh = dp(40)
        val x = (cardLoc[0] - rootLoc[0] + card.width - deleteBtnLeftMargin()).coerceAtLeast(0)
        val y = (cardLoc[1] - rootLoc[1] + (card.height - bh) / 2).coerceAtLeast(0)
        val lp = btn.layoutParams as FrameLayout.LayoutParams
        if (lp.leftMargin != x || lp.topMargin != y) {
            lp.leftMargin = x
            lp.topMargin = y
            btn.layoutParams = lp
        }
        // 删除键藏在卷纸便签下面：被卷起的纸盖住的部分裁掉，随卷起逐渐露出
        val vw = (card as? NoteCardView)?.visibleWidth ?: -1f
        val cut = if (vw >= 0f) card.width - vw else 0f
        val visibleRight = card.width - cut                 // 可见纸右边缘（卡片坐标）
        val btnLeft = card.width - deleteBtnLeftMargin()    // 按钮左边缘（固定）
        val clipLeft = (visibleRight - btnLeft).coerceIn(0f, bw.toFloat())
        btn.clipBounds = Rect(clipLeft.toInt(), 0, bw, bh)
    }

    private fun finishDrag() {
        val card = dragCard ?: return
        dragging = false
        dragEdit?.parent?.requestDisallowInterceptTouchEvent(false)
        if (dragMode == MODE_SWIPE) {
            if (armedDelete) {
                pendingDelete = true
                pendingCardId = dragId
                // 松手后保证删除键完整露出：裁剪固定到刚好露出按钮的宽度
                applyDeleteClip(card, deleteCutMax().toFloat())
                positionDeleteButton(card)
                return
            }
            // 已往右拉回：让展开动画继续播完，只清理拖动状态
            card.translationY = 0f
            card.translationZ = dp(3).toFloat()
            card.scaleX = 1f
            card.scaleY = 1f
            hideDeleteButton()
            dragCard = null
            dragEdit = null
            dragId = 0L
            pendingCardId = 0L
            armedDelete = false
            pendingDelete = false
            lastTargetIndex = -1
            shiftDelta.clear()
            dragMode = MODE_NONE
            return
        }
        val targetIndex = targetIndexFor(card)
        val targetY = slotTranslationY(card, targetIndex)
        val movedId = dragId
        card.animate().translationY(targetY).scaleX(1f).scaleY(1f).setDuration(160).withEndAction {
            val from = items.indexOfFirst { it.id == movedId }
            if (from >= 0 && targetIndex != from) {
                val it = items.removeAt(from)
                items.add(targetIndex.coerceIn(0, items.size), it)
                normalizeOrder()
                NoteStore.save(prefs, items)
                resetDragState()
                renderAll()
            } else {
                resetDragState()
            }
        }.start()
    }

    /** 纸中心落在剩余纸张列表中的插入位置 */
    private fun targetIndexFor(card: FrameLayout): Int {
        val centerY = card.top + card.translationY + card.height / 2f
        var idx = 0
        for (item in items) {
            if (item.id == dragId) continue
            val other = cardById[item.id] ?: continue
            val mid = other.top + other.height / 2f
            if (centerY > mid) idx++
        }
        return idx
    }

    private fun slotTranslationY(card: FrameLayout, targetIndex: Int): Float {
        val others = items.filter { it.id != dragId }.mapNotNull { item -> cardById[item.id]?.let { item.id to it } }
        val gap = dp(14)
        if (others.isEmpty()) return -card.top.toFloat()
        // 其他纸已让位：按其让位后的实际位置算空位的顶端
        fun topOf(p: Pair<Long, FrameLayout>): Int =
            p.second.top + (shiftDelta[p.first] ?: 0f).toInt()
        val targetTop: Int = when {
            targetIndex <= 0 -> {
                val first = others.first()
                topOf(first) - gap - card.height
            }
            targetIndex >= others.size -> {
                val last = others.last()
                topOf(last) + last.second.height + gap
            }
            else -> {
                val prev = others[targetIndex - 1]
                topOf(prev) + prev.second.height + gap
            }
        }
        return (targetTop - card.top).toFloat()
    }

    private fun resetDragState() {
        val card = dragCard
        if (card != null) {
            card.translationY = 0f
            card.translationZ = dp(3).toFloat()
            card.scaleX = 1f
            card.scaleY = 1f
            (card as? NoteCardView)?.let {
                it.cancelUnroll()
                it.visibleWidth = -1f
                it.rollFraction = 0f
            }
        }
        // 让位的其他纸归位
        for (id in shiftDelta.keys) {
            cardById[id]?.let { it.animate().cancel(); it.translationY = 0f }
        }
        shiftDelta.clear()
        lastTargetIndex = -1
        dragCard = null
        dragEdit = null
        dragId = 0L
        pendingCardId = 0L
        armedDelete = false
        pendingDelete = false
        dragMode = MODE_NONE
        hideDeleteButton()
    }

    private fun cancelPendingDelete() {
        if (!pendingDelete) return
        val card = dragCard
        val nc = card as? NoteCardView
        pendingDelete = false
        pendingCardId = 0L
        armedDelete = false
        hideDeleteButton()
        if (card != null && card.isAttachedToWindow && nc != null && nc.visibleWidth >= 0f) {
            // 点击恢复原状：卷起的纸卷先平滑展开，再清理状态
            nc.animateUnroll(180) {
                if (!dragging && !pendingDelete && dragCard === card) resetDragState()
            }
        } else {
            resetDragState()
        }
    }

    private fun deletePaper(id: Long) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) {
            items.removeAt(idx)
            if (items.isEmpty()) {
                items.add(NoteItem(newId(), "", 0L, 0))
            }
            normalizeOrder()
            NoteStore.save(prefs, items)
        }
        resetDragState()
        renderAll()
    }

    // ---------------- @ 复选框 ----------------

    private fun handleCheckboxTap(edit: EditText, ev: MotionEvent): Boolean {
        val layout = edit.layout ?: return false
        val lx = (ev.x - edit.totalPaddingLeft + edit.scrollX)
            .coerceIn(0f, maxOf(0, layout.width - 1).toFloat())
        val ly = (ev.y - edit.totalPaddingTop + edit.scrollY)
            .coerceIn(0f, maxOf(0, layout.height - 1).toFloat())
        val line = layout.getLineForVertical(ly.toInt())
        val off = layout.getOffsetForHorizontal(line, lx)
        val text = edit.text
        val spans = text.getSpans(
            maxOf(0, off - 1), minOf(text.length, off + 1), ImageSpan::class.java
        )
        val hit = spans.firstOrNull { off in text.getSpanStart(it)..text.getSpanEnd(it) } ?: return false
        toggleTodo(edit, hit)
        return true
    }

    private fun toggleTodo(edit: EditText, span: ImageSpan) {
        val text = edit.text
        val s = text.getSpanStart(span)
        val e = text.getSpanEnd(span)
        if (s < 0 || e <= s) return
        val done = (e - s) >= 2
        text.replace(s, e, if (done) "@" else "@#")
        applyTodoSpans(text, edit)
        updateItemText(editIdOf(edit), text.toString())
    }

    private fun editIdOf(edit: EditText): Long {
        for ((id, e) in editById) if (e === edit) return id
        return 0L
    }

    /** 把文本里所有任务标记重画成复选框/@#完成态（灰度+删除线） */
    private fun applyTodoSpans(editable: Editable, edit: EditText) {
        editable.getSpans(0, editable.length, ImageSpan::class.java).forEach { editable.removeSpan(it) }
        editable.getSpans(0, editable.length, ForegroundColorSpan::class.java).forEach { editable.removeSpan(it) }
        editable.getSpans(0, editable.length, StrikethroughSpan::class.java).forEach { editable.removeSpan(it) }
        val s = editable.toString()
        var from = 0
        while (from < s.length) {
            val at = s.indexOf('@', from)
            if (at < 0) break
            var lineEnd = s.indexOf('\n', at)
            if (lineEnd < 0) lineEnd = s.length
            val nextAt = s.indexOf('@', at + 1)
            val end = if (nextAt in 0 until lineEnd) nextAt else lineEnd
            val done = at + 1 < end && s[at + 1] == '#'
            val markerEnd = if (done) at + 2 else at + 1
            val boxDrawable = TodoBoxDrawable(dp(20), done, dp(4))
            val box = CenteredImageSpan(boxDrawable)
            editable.setSpan(box, at, markerEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (done && markerEnd < end) {
                editable.setSpan(
                    ForegroundColorSpan(Color.parseColor("#9E9E9E")),
                    markerEnd, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                editable.setSpan(
                    StrikethroughSpan(), markerEnd, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            from = end
        }
    }

    companion object {
        private const val MODE_NONE = 0
        private const val MODE_SWIPE = 1     // 左滑卷纸露出删除键
        private const val MODE_REORDER = 2   // 长按上下拖动排序
    }
}
