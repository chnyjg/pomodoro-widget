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
    private var armedDelete = false
    private var pendingDelete = false
    private var longPress: Runnable? = null
    private var dragCard: FrameLayout? = null
    private var dragEdit: EditText? = null
    private var dragId = 0L
    private var downX = 0f
    private var downY = 0f
    private var lockedY = 0f
    private var touchMoved = false
    private var lastTargetIndex = -1
    private val shiftDelta = HashMap<Long, Float>()   // 拖动时其他纸让位的位移（便签 id -> 位移）

    init {
        root.isFocusableInTouchMode = true
        root.isClickable = true
        root.setOnClickListener { cancelPendingDelete() }
        stack.setOnClickListener { cancelPendingDelete() }
        loadAndMigrate()
        buildDeleteButton()
    }

    private fun dp(v: Int): Int = (v * act.resources.displayMetrics.density).toInt()

    /** 单张便签纸的初始高度：约页面 1/3 */
    private fun minCardHeight(): Int {
        val h = root.height
        if (h > dp(120)) return h / 3
        return (act.resources.displayMetrics.heightPixels * 0.30f).toInt()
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

    /** 载入数据；旧版一条便签里含多段的，按换行拆成多张纸 */
    private fun loadAndMigrate() {
        items = NoteStore.load(prefs)
        var changed = false
        if (items.any { it.text.contains('\n') }) {
            val out = ArrayList<NoteItem>()
            var seq = 0
            for (old in items) {
                val parts = old.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.isEmpty()) {
                    out.add(old.copy(color = seq % palette.size))
                    seq++
                } else {
                    for (p in parts) {
                        out.add(NoteItem(newId(), p, 0L, seq % palette.size))
                        seq++
                    }
                }
            }
            items = out
            normalizeOrder()
            changed = true
        }
        if (items.isEmpty()) {
            items.add(NoteItem(System.currentTimeMillis(), "", System.currentTimeMillis(), 0))
            changed = true
        }
        if (changed) NoteStore.save(prefs, items)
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
            val t = e.text.toString()
            if (!t.contains('\n')) updateItemText(item.id, t)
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

    private fun cardBackground(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(8).toFloat()
    }

    private fun buildCard(item: NoteItem): FrameLayout {
        val minH = minCardHeight()
        val color = palette[item.color.mod(palette.size)]
        val card = FrameLayout(act).apply {
            background = cardBackground(color)
            elevation = dp(3).toFloat()
            clipToPadding = false
            clipChildren = false
            setPadding(dp(16), dp(14), dp(16), dp(14))
            minimumHeight = minH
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
            minimumHeight = (minH - dp(28)).coerceAtLeast(dp(60))
        }
        suppress = true
        edit.setText(item.text)
        applyTodoSpans(edit.text, edit)
        suppress = false

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (suppress) return
                if (s.contains('\n')) {
                    splitOnNewline(item.id, edit, s)
                    return
                }
                applyTodoSpans(s, edit)
                updateItemText(item.id, s.toString())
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

    /** 回车换行：换行前内容留在本纸，换行后内容（可能为空）放进下方新纸，颜色与上一张不同 */
    private fun splitOnNewline(itemId: Long, edit: EditText, s: Editable) {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx < 0) return
        val str = s.toString()
        val parts = str.split('\n')
        val before = parts[0]
        val afterParts = parts.drop(1)

        suppress = true
        if (s.length != before.length || s.toString() != before) {
            s.replace(0, s.length, before)
        }
        suppress = false
        items[idx] = items[idx].copy(text = before)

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
        val focusId = if (newIds.isNotEmpty()) newIds.last() else items.getOrNull(insertAt)?.id
        if (focusId != null) {
            val pos = if (newIds.size > 1) (editById[focusId]?.text?.length ?: 0) else 0
            focusEdit(focusId, pos)
        }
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
                    cancelPendingDelete()
                    return true
                }
                dragging = false
                armedDelete = false
                touchMoved = false
                downX = ev.rawX
                downY = ev.rawY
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
                return false
            }
            MotionEvent.ACTION_UP -> {
                longPress?.let { edit.removeCallbacks(it) }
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
                if (dragging) finishDrag()
                return false
            }
        }
        return false
    }

    private fun startDrag(card: FrameLayout, edit: EditText, id: Long) {
        dragging = true
        armedDelete = false
        pendingDelete = false
        dragCard = card
        dragEdit = edit
        dragId = id
        lockedY = 0f
        lastTargetIndex = items.indexOfFirst { it.id == id }
        shiftDelta.clear()
        edit.isPressed = false
        edit.parent?.requestDisallowInterceptTouchEvent(true)
        card.translationZ = dp(10).toFloat()
        card.animate().scaleX(1.02f).scaleY(1.02f).setDuration(100).start()
    }

    private fun handleDrag(ev: MotionEvent) {
        val card = dragCard ?: return
        val dx = ev.rawX - downX
        val dy = ev.rawY - downY
        val threshold = dp(56).toFloat()
        if (dx < -threshold) {
            if (!armedDelete) {
                armedDelete = true
                lockedY = card.translationY
                resetOthersShift()
                showDeleteButton()
            }
            // 左滑删除：纸的左端和上下位置不动，只从右端逐渐裁掉，露出右侧删除键
            card.translationY = lockedY
            val visibleW = (card.width + dx).toInt().coerceIn(dp(24), card.width)
            card.clipBounds = Rect(0, 0, visibleW, card.height)
            positionDeleteButton(card)
        } else {
            if (armedDelete) {
                armedDelete = false
                hideDeleteButton()
                card.clipBounds = null
            }
            card.translationY = dy
            // 其他便签纸自动让位：在目标位置空出一块空间，提示可以松手放下
            shiftOthers(targetIndexFor(card))
        }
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
        deleteBtn?.visibility = View.GONE
    }

    private fun positionDeleteButton(card: FrameLayout) {
        val btn = deleteBtn ?: return
        val cardLoc = IntArray(2)
        card.getLocationInWindow(cardLoc)
        val rootLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        val bw = dp(60)
        val bh = dp(40)
        val x = (cardLoc[0] - rootLoc[0] + card.width - bw - dp(8)).coerceAtLeast(0)
        val y = (cardLoc[1] - rootLoc[1] + (card.height - bh) / 2).coerceAtLeast(0)
        val lp = btn.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = x
        lp.topMargin = y
        btn.layoutParams = lp
    }

    private fun finishDrag() {
        val card = dragCard ?: return
        dragging = false
        dragEdit?.parent?.requestDisallowInterceptTouchEvent(false)
        if (armedDelete) {
            pendingDelete = true
            positionDeleteButton(card)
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
            card.clipBounds = null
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
        armedDelete = false
        pendingDelete = false
        hideDeleteButton()
    }

    private fun cancelPendingDelete() {
        if (!pendingDelete) return
        resetDragState()
        renderAll()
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
}
