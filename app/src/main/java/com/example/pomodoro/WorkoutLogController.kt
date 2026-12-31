package com.example.pomodoro

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.roundToInt

/**
 * 记录一组运动的共用控制器：左侧动作标签，点选后右侧输入本次量，实时显示今日累计。
 * 由 WorkoutLogActivity（木鱼/日历等外部入口）与 MainActivity 的「运动」标签共用。
 */
class WorkoutLogController(
    private val activity: AppCompatActivity,
    private val root: View,
    private val prefs: SharedPreferences,
    val date: String,
    private val embedded: Boolean = false,
    private val onBack: (() -> Unit)? = null
) {
    companion object {
        const val REQ_EXERCISE = 102
        private const val MAX_VALUE = 999   // 个数类单组上限
        private const val MAX_MINUTE = 99   // 时间类分钟上限
        private const val SEC_INDEX_MAX = 11 // 0~55 秒，5 秒一档共 12 档
        private val STEP5_EXERCISES = setOf("健腹轮") // 个数滚轮按 5 一档的动作
        private const val STEP10_KEYWORD = "俄罗斯转体" // 名称含此关键字的动作按 10 一档

        private fun stepFor(name: String): Int = when {
            name.contains(STEP10_KEYWORD) -> 10
            name in STEP5_EXERCISES -> 5
            else -> 1
        }

        // 今天已记录的动作按点选/记录顺序上不同底色（前两个：淡红 / 淡绿），今天没做的保持白色
        private val PICK_COLORS = intArrayOf(
            0xFFFFD9D9.toInt(), // 淡红
            0xFFD9F2D9.toInt(), // 淡绿
            0xFFFFE8C8.toInt(), // 淡橙
            0xFFD6E8FF.toInt(), // 淡蓝
            0xFFEEDBFF.toInt()  // 淡紫
        )
    }

    private val ctx: Context = activity
    private lateinit var wheelSingle: WheelPicker
    private lateinit var wheelMinute: WheelPicker
    private lateinit var wheelSecond: WheelPicker
    private lateinit var wheelContainer: LinearLayout
    private lateinit var detailScroll: ScrollView
    private lateinit var detailList: LinearLayout
    private lateinit var tvActiveName: TextView
    private lateinit var tvActiveCum: TextView
    private lateinit var tagList: LinearLayout

    private val values = LinkedHashMap<String, Float>()      // 动作名 -> 本次值（个/总秒数/分钟数）
    private val units = LinkedHashMap<String, String>()      // 动作名 -> 单位
    private val weights = HashMap<String, Int>()             // 动作名 -> 负重数值（0 为自重）
    private val weightUnits = HashMap<String, String>()      // 动作名 -> 负重单位（千克/磅）
    private val baseTotals = HashMap<String, Float>()        // 动作名 -> 今日已记录合计
    private val tagViews = HashMap<String, LinearLayout>()   // 动作名 -> 标签容器（左名称 / 右今日数量）
    private val pickedOrder = ArrayList<String>()             // 点选/调过的动作，按先后排序（仅用于标签染色顺序）
    private val editedInGroup = LinkedHashSet<String>()       // 本组真正调过滚轮的动作，保存名单只认这些 + 当前动作
    private var addTagBtn: View? = null                       // 末尾「＋ 新增动作」，重排时保持在最后
    private var activeName = ""
    private var detailMode = false                            // true：右侧显示该动作今日每组明细，false：显示滚轮输入
    private var suppressTagClick = false                      // 滑动经过选中后，抑制这次触摸末尾的点击
    private var swipeDownY = 0f
    private var swipeMoved = false

    init { setup() }

    private fun isTimeUnit(unit: String) = unit == "秒" || unit == "分钟"

    fun setup() {
        if (embedded) {
            root.findViewById<View>(R.id.tv_title).visibility = View.GONE
            root.findViewById<View>(R.id.btn_back).setOnClickListener { onBack?.invoke() }
        } else {
            root.findViewById<TextView>(R.id.tv_title).text =
                if (date == TimerService.todayStr()) "记录本组运动" else "补录运动"
        }

        val exercises = WorkoutStore.loadExercises(prefs)
        tagList = root.findViewById(R.id.tag_list)
        val btnSave = root.findViewById<TextView>(R.id.btn_save_group)
        wheelContainer = root.findViewById(R.id.wheel_container)
        detailScroll = root.findViewById(R.id.detail_scroll)
        detailList = root.findViewById(R.id.detail_list)
        tvActiveName = root.findViewById(R.id.tv_active_name)
        tvActiveCum = root.findViewById(R.id.tv_active_cum)
        tvActiveCum.visibility = View.GONE

        if (exercises.isEmpty()) {
            root.findViewById<View>(R.id.wheel_area).visibility = View.GONE
            btnSave.text = "去添加动作"
            btnSave.setOnClickListener { openExerciseConfig() }
            return
        }

        baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
        // 预填上次每个动作做的量（单位一致才采用），不用每次都从 0 开始滑
        val lastItems = WorkoutStore.lastItems(prefs)
        for (e in exercises) {
            val prev = lastItems[e.name]
            values[e.name] = if (prev != null && prev.unit == e.unit) prev.value else 0f
            units[e.name] = e.unit
            weights[e.name] = e.weight
            weightUnits[e.name] = e.weightUnit
        }

        // 滚轮：个数单列 / 时间分+秒两列
        wheelSingle = WheelPicker(ctx).apply {
            minValue = 0; maxValue = MAX_VALUE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        wheelMinute = WheelPicker(ctx).apply {
            minValue = 0; maxValue = MAX_MINUTE; unit = "'"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { marginEnd = (4 * ctx.resources.displayMetrics.density).toInt() }
        }
        wheelSecond = WheelPicker(ctx).apply {
            minValue = 0; maxValue = SEC_INDEX_MAX; step = 5; unit = "''"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        wheelContainer.addView(wheelSingle)
        wheelContainer.addView(wheelMinute)
        wheelContainer.addView(wheelSecond)

        wheelSingle.onValueChanged = { idx ->
            val name = activeName
            if (name.isNotEmpty() && !isTimeUnit(units[name] ?: "")) {
                values[name] = (idx * wheelSingle.step).toFloat()
                editedInGroup.add(name)
                if (!pickedOrder.contains(name)) pickedOrder.add(name)
                refreshAllTags()
                refreshWheelHeader()
            }
        }
        val onTimeChanged: (Int) -> Unit = {
            val name = activeName
            if (name.isNotEmpty() && isTimeUnit(units[name] ?: "")) {
                val totalSec = wheelMinute.value * 60 + wheelSecond.value * 5
                values[name] = if (units[name] == "秒") totalSec.toFloat() else totalSec / 60f
                editedInGroup.add(name)
                if (!pickedOrder.contains(name)) pickedOrder.add(name)
                refreshAllTags()
                refreshWheelHeader()
            }
        }
        wheelMinute.onValueChanged = onTimeChanged
        wheelSecond.onValueChanged = onTimeChanged

        buildTags(exercises)
        reorderTags()
        select(activeTagOrder().first(), userPick = false)
        attachTagSwipe()
        btnSave.setOnClickListener { save() }
    }

    /**
     * 手指在左侧动作列表上下滑动时，划到哪个动作就把右侧切换到该动作的名称/单位/数值；
     * 列表本身仍可正常滚动（触达更多动作）。点击语义保留：点别的动作切换，再点当前动作看明细。
     * 同时挂在 ScrollView 和每个标签上，共用一套状态：DOWN 常被子标签消费，滚动后 MOVE 归 ScrollView，
     * 两处都能收到事件，避免中途丢手势。
     */
    private fun attachTagSwipe() {
        val scroll = root.findViewById<ScrollView>(R.id.tag_scroll) ?: return
        scroll.setOnTouchListener { _, ev -> onTagSwipeEvent(ev); false }
        for (tag in tagViews.values) {
            tag.setOnTouchListener { _, ev -> onTagSwipeEvent(ev); false }
        }
    }

    private fun onTagSwipeEvent(ev: MotionEvent) {
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDownY = ev.rawY
                swipeMoved = false
                suppressTagClick = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!swipeMoved && kotlin.math.abs(ev.rawY - swipeDownY) > slop) swipeMoved = true
                if (swipeMoved) {
                    val hit = tagNameAtRawY(ev.rawY)
                    if (hit != null && hit != activeName) select(hit, userPick = false)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swipeMoved) suppressTagClick = true
            }
        }
    }

    private fun tagNameAtRawY(rawY: Float): String? {
        val loc = IntArray(2)
        for ((name, tag) in tagViews) {
            if (!tag.isAttachedToWindow) continue
            tag.getLocationInWindow(loc)
            if (rawY >= loc[1] && rawY < loc[1] + tag.height) return name
        }
        return null
    }

    private fun openExerciseConfig() {
        activity.startActivityForResult(Intent(activity, ExerciseConfigActivity::class.java), REQ_EXERCISE)
    }

    /** 从动作设置页返回：把新增动作补进本次数据与标签，保留已填的值 */
    fun onExerciseConfigResult() {
        if (WorkoutStore.loadExercises(prefs).isEmpty()) return
        if (tagViews.isEmpty()) setup() else reloadAfterConfig()
    }

    /** 构建左侧动作标签（今天已记录的在前），末尾加「＋ 新增动作」入口 */
    private fun buildTags(ordered: List<WorkoutStore.Exercise>) {
        tagList.removeAllViews()
        tagViews.clear()
        // 统一固定高度，做没做过的标签方框一样大
        val tagHeight = (60 * ctx.resources.displayMetrics.density).toInt()
        val padH = (12 * ctx.resources.displayMetrics.density).toInt()
        for (e in ordered) {
            val tag = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH, 0, padH, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    tagHeight
                ).apply { bottomMargin = 8 }
                setOnClickListener { onTagClick(e.name) }
            }
            val nameTv = TextView(ctx).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            val countTv = TextView(ctx).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (4 * ctx.resources.displayMetrics.density).toInt() }
            }
            tag.addView(nameTv)
            tag.addView(countTv)
            tagViews[e.name] = tag
            tagList.addView(tag)
        }
        // 末尾加号：进入动作设置页新增项目
        val addBtn = TextView(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(12, 12, 12, 12)
            text = "＋ 新增动作"
            textSize = 14f
            setTextColor(0xFF2E7D32.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                tagHeight
            ).apply { bottomMargin = 8 }
            background = GradientDrawable().apply {
                setColor(0xFFF1F8E9.toInt())
                setStroke(2, 0xFFA5D6A7.toInt())
                cornerRadius = 8 * ctx.resources.displayMetrics.density
            }
            setOnClickListener { openExerciseConfig() }
        }
        addTagBtn = addBtn
        tagList.addView(addBtn)
    }

    /** 当前标签顺序（不含末尾新增按钮） */
    private fun activeTagOrder(): List<String> {
        val res = ArrayList<String>()
        for (i in 0 until tagList.childCount) {
            val child = tagList.getChildAt(i)
            if (child === addTagBtn) continue
            val name = tagViews.entries.firstOrNull { it.value === child }?.key ?: continue
            res.add(name)
        }
        return res
    }

    /**
     * 按「今日已记录在上、未记录在下」重排左侧标签：
     * - 今日有记录的动作排到最前，按当天第一次记录的时间先后
     * - 没记录的保持原有相对顺序排在下面
     * 末尾「＋ 新增动作」始终留在最后。
     */
    private fun reorderTags() {
        val current = activeTagOrder()
        if (current.isEmpty()) return
        val recordedToday = ArrayList<String>()
        for (g in WorkoutStore.groupsOn(prefs, date)) {
            for (it in g.items) {
                if (it.value > 0f && !recordedToday.contains(it.name) && current.contains(it.name)) {
                    recordedToday.add(it.name)
                }
            }
        }
        val ordered = ArrayList<String>()
        ordered.addAll(recordedToday)
        for (n in current) if (!ordered.contains(n)) ordered.add(n)
        if (ordered == current) return
        val addBtn = addTagBtn
        tagList.removeAllViews()
        for (n in ordered) tagViews[n]?.let { tagList.addView(it) }
        if (addBtn != null) tagList.addView(addBtn)
    }

    /** 从动作设置页返回：把新增动作补进本次数据与标签，保留已填的值 */
    private fun reloadAfterConfig() {
        val fresh = WorkoutStore.loadExercises(prefs)
        if (fresh.isEmpty()) return
        val lastItems = WorkoutStore.lastItems(prefs)
        for (e in fresh) {
            if (!values.containsKey(e.name)) {
                val prev = lastItems[e.name]
                values[e.name] = if (prev != null && prev.unit == e.unit) prev.value else 0f
            }
            units[e.name] = e.unit
            weights[e.name] = e.weight
            weightUnits[e.name] = e.weightUnit
        }
        baseTotals.clear()
        baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
        buildTags(fresh)
        reorderTags()
        if (activeName.isEmpty() || !fresh.any { it.name == activeName }) {
            select(activeTagOrder().first(), userPick = false)
        } else {
            refreshAllTags()
            refreshWheelHeader()
        }
    }

    /** 点击动作标签：点别的动作切到该动作的滚轮输入；再点一次当前动作，在「输入 / 今日每组明细」之间切换 */
    private fun onTagClick(name: String) {
        if (suppressTagClick) {
            suppressTagClick = false
            return
        }
        if (name == activeName) {
            if (detailMode) select(name, userPick = false) else showDetail()
        } else {
            select(name)
        }
    }

    private fun select(name: String, userPick: Boolean = true) {
        if (userPick && !pickedOrder.contains(name)) pickedOrder.add(name)
        activeName = name
        detailMode = false
        detailScroll.visibility = View.GONE
        wheelContainer.visibility = View.VISIBLE
        val unit = units[name] ?: ""
        val isTime = isTimeUnit(unit)
        wheelSingle.visibility = if (isTime) View.GONE else View.VISIBLE
        wheelMinute.visibility = if (isTime) View.VISIBLE else View.GONE
        wheelSecond.visibility = if (isTime) View.VISIBLE else View.GONE

        val v = values[name] ?: 0f
        if (isTime) {
            val totalSec = if (unit == "秒") v.roundToInt() else (v * 60f).roundToInt()
            var m = totalSec / 60
            var secIdx = ((totalSec % 60) / 5.0).roundToInt()
            if (secIdx > SEC_INDEX_MAX) { secIdx = 0; m += 1 }
            wheelMinute.setValue(m.coerceIn(0, MAX_MINUTE))
            wheelSecond.setValue(secIdx.coerceIn(0, SEC_INDEX_MAX))
        } else {
            val step = stepFor(name)
            wheelSingle.step = step
            wheelSingle.maxValue = MAX_VALUE / step
            wheelSingle.unit = WorkoutStore.displayUnit(unit)
            val idx = (v / step).roundToInt().coerceIn(0, wheelSingle.maxValue)
            values[name] = (idx * step).toFloat()
            wheelSingle.setValue(idx)
        }
        refreshAllTags()
        refreshWheelHeader()
    }

    private fun showDetail() {
        detailMode = true
        wheelContainer.visibility = View.GONE
        detailScroll.visibility = View.VISIBLE
        refreshDetail()
    }

    private fun refreshDetail() {
        detailList.removeAllViews()
        val name = activeName
        val unit = units[name] ?: ""
        val dp = ctx.resources.displayMetrics.density
        tvActiveName.text = label(name, selected = true, tail = " · 今日明细", header = true)

        val groups = WorkoutStore.groupsOn(prefs, date)
        var idx = 0
        var total = 0f
        for (g in groups) {
            val item = g.items.firstOrNull { it.name == name } ?: continue
            idx++
            total += item.value
            val row = buildDetailRow(
                title = "第 $idx 组",
                value = if (item.weight > 0) "${WorkoutStore.fmtWeight(item.weight, item.weightUnit)} · ${WorkoutStore.fmtAmount(item.value, item.unit)}"
                        else WorkoutStore.fmtAmount(item.value, item.unit),
                time = g.time,
                dp = dp
            )
            row.setOnClickListener { editGroupValue(g, item) }
            detailList.addView(row)
        }

        if (idx > 0) {
            val tvSum = TextView(ctx).apply {
                text = "共 $idx 组 · 合计 ${WorkoutStore.fmtAmount(total, unit)}"
                textSize = 13f
                setTextColor(0xFF2E7D32.toInt())
                gravity = Gravity.CENTER
                setPadding(0, (dp * 8).toInt(), 0, 0)
            }
            detailList.addView(tvSum)
        }

        tvActiveCum.visibility = View.GONE
    }

    private fun editGroupValue(group: WorkoutStore.WorkoutGroup, item: WorkoutStore.WorkoutItem) {
        val dp = ctx.resources.displayMetrics.density
        val isTime = isTimeUnit(item.unit)
        val edit = EditText(ctx).apply {
            inputType = if (isTime) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        else InputType.TYPE_CLASS_NUMBER
            setText(WorkoutStore.fmtValue(item.value))
            setSelection(text.length)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(0, (dp * 8).toInt(), 0, (dp * 8).toInt())
        }
        val box = FrameLayout(ctx).apply {
            setPadding((dp * 24).toInt(), (dp * 4).toInt(), (dp * 24).toInt(), 0)
            addView(edit, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("修改第 ${group.time} 这一组 · ${item.name}")
            .setView(box)
            .setNeutralButton("删除", null)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                setTextColor(0xFFD32F2F.toInt())
                setOnClickListener { confirmRemoveGroupItem(group, item, dialog) }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = edit.text.toString().trim().toFloatOrNull()
                if (v == null || v <= 0f) return@setOnClickListener
                if (WorkoutStore.updateItemValue(prefs, group.id, item.name, v)) {
                    baseTotals.clear()
                    baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
                    reorderTags()
                    refreshAllTags()
                    refreshDetail()
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmRemoveGroupItem(
        group: WorkoutStore.WorkoutGroup,
        item: WorkoutStore.WorkoutItem,
        editDialog: AlertDialog
    ) {
        AlertDialog.Builder(activity)
            .setTitle("删除这一组？")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                if (WorkoutStore.removeItemFromGroup(prefs, group.id, item.name)) {
                    baseTotals.clear()
                    baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
                    reorderTags()
                    refreshAllTags()
                    refreshDetail()
                }
                editDialog.dismiss()
            }
            .show()
    }

    private fun buildDetailRow(title: String, value: String, time: String, dp: Float): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((dp * 10).toInt(), (dp * 10).toInt(), (dp * 10).toInt(), (dp * 10).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (dp * 6).toInt() }
            background = GradientDrawable().apply {
                setColor(0xFFF5F7F5.toInt())
                cornerRadius = dp * 8
            }
        }
        val left = TextView(ctx).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF333333.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        val tvValue = TextView(ctx).apply {
            text = value
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF1B5E20.toInt())
            gravity = Gravity.END
        }
        val tvTime = TextView(ctx).apply {
            text = time
            textSize = 11f
            setTextColor(0xFF999999.toInt())
            gravity = Gravity.END
        }
        right.addView(tvValue)
        if (time.isNotEmpty()) right.addView(tvTime)
        row.addView(left)
        row.addView(right)
        return row
    }

    /** 动作标签/标题：名称加深加粗，负重第二行小一号；名称后不带计量单位（撇号只跟具体时间数值） */
    private fun label(name: String, selected: Boolean = false, tail: String = "", header: Boolean = false): CharSequence {
        val w = WorkoutStore.fmtWeight(weights[name] ?: 0, weightUnits[name] ?: WorkoutStore.WEIGHT_KG)
        return if (header) {
            WorkoutStore.styledLabel(
                ctx, name, w, tail,
                nameColor = 0xFF2E7D32.toInt(), subColor = 0xFF66BB6A.toInt(),
                nameSp = 18f, subSp = 14f
            )
        } else {
            WorkoutStore.styledLabel(
                ctx, name, w, tail,
                nameColor = if (selected) 0xFF144018.toInt() else 0xFF1A1A1A.toInt(),
                subColor = if (selected) 0xFF2E7D32.toInt() else 0xFF777777.toInt()
            )
        }
    }

    /** 只有今天真正记录过（今日已记 > 0）才算有记录；上次预填值不算 */
    private fun hasRecord(name: String): Boolean =
        (baseTotals[name] ?: 0f) > 0f

    private fun coloredOrder(): List<String> {
        val res = ArrayList<String>()
        for (n in pickedOrder) if (hasRecord(n)) res.add(n)
        for (n in tagViews.keys) if (hasRecord(n) && !res.contains(n)) res.add(n)
        return res
    }

    private fun refreshTag(name: String) {
        val tag = tagViews[name] ?: return
        val saved = baseTotals[name] ?: 0f
        val selected = name == activeName
        val nameTv = tag.getChildAt(0) as TextView
        val countTv = tag.getChildAt(1) as TextView
        nameTv.text = label(name, selected = selected)
        // 只显示今日已记录的数量，简化成右侧一个数字；今天没做则不显示
        countTv.text = if (saved > 0f) WorkoutStore.fmtValue(saved) else ""
        val idx = if (hasRecord(name)) coloredOrder().indexOf(name) else -1
        val bgColor = if (idx >= 0) PICK_COLORS[idx % PICK_COLORS.size] else 0xFFFFFFFF.toInt()
        tag.background = tagBg(selected, bgColor)
        val fg = if (selected) 0xFF1B5E20.toInt() else 0xFF333333.toInt()
        countTv.setTextColor(fg)
    }

    private fun refreshAllTags() {
        for (key in tagViews.keys) refreshTag(key)
    }

    private fun refreshWheelHeader() {
        if (detailMode) return
        tvActiveName.text = label(activeName, selected = true, header = true)
        tvActiveCum.visibility = View.GONE
    }

    private fun tagBg(selected: Boolean, bgColor: Int) = GradientDrawable().apply {
        setColor(bgColor)
        setStroke(if (selected) 3 else 2, if (selected) 0xFF4CAF50.toInt() else 0xFFE0E0E0.toInt())
        // cornerRadius 单位是 px，按 dp 换算成 8dp，与右侧输入框圆角一致
        cornerRadius = 8 * ctx.resources.displayMetrics.density
    }

    private fun save() {
        // 正在看今日明细时不是输入组，不保存，避免把查看动作的预填值写进今天
        if (detailMode) return
        // 只保存「本组真正动过滚轮的动作」+「当前选中的这一个动作」：
        // 点开某个动作看一眼不该把它昨天的预填值存进今天（昨天预填值来自 lastItems）。
        val names = LinkedHashSet<String>()
        names.addAll(editedInGroup)
        if (activeName.isNotEmpty()) names.add(activeName)
        val items = mutableListOf<WorkoutStore.WorkoutItem>()
        for (name in names) {
            val v = values[name] ?: 0f
            if (v > 0f) items.add(WorkoutStore.WorkoutItem(
                name, units[name] ?: "", v, weights[name] ?: 0,
                weightUnits[name] ?: WorkoutStore.WEIGHT_KG
            ))
        }
        WorkoutStore.addGroup(prefs, date, WorkoutStore.nowTime(), items)
        baseTotals.clear()
        baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
        // 保存后按「今日已记录在上、未记录在下」重排标签
        reorderTags()
        // 保留本次填的数值：下一组大概率也是同样的量，不用重新滑回 22
        pickedOrder.clear()
        editedInGroup.clear()
        select(activeName, userPick = false)
    }
}
