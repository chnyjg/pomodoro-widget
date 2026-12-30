package com.example.pomodoro

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.roundToInt

/**
 * 记录一组运动：左侧动作标签，点选后右侧输入本次量，实时显示今日累计。
 * 按个数的动作用单列大滚轮；按时间的动作用「分钟 + 秒」两列滚轮，秒按 5 秒一档。
 * 再点一次当前已选动作，右侧切换成该动作今日每组明细列表；再点一次切回滚轮输入。
 */
class WorkoutLogActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "workout_date"
        const val EXTRA_FROM_FLOAT = "from_float"   // 从桌面悬浮窗木鱼进入：保存后直接回桌面
        private const val MAX_VALUE = 999   // 个数类单组上限
        private const val MAX_MINUTE = 99   // 时间类分钟上限
        private const val SEC_INDEX_MAX = 11 // 0~55 秒，5 秒一档共 12 档

        // 本次点选过的动作按点选顺序上不同底色（前两个：淡红 / 淡绿），未点选保持白色
        private val PICK_COLORS = intArrayOf(
            0xFFFFD9D9.toInt(), // 淡红
            0xFFD9F2D9.toInt(), // 淡绿
            0xFFFFE8C8.toInt(), // 淡橙
            0xFFD6E8FF.toInt(), // 淡蓝
            0xFFEEDBFF.toInt()  // 淡紫
        )
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var date: String
    private var fromFloat = false
    private lateinit var wheelSingle: WheelPicker
    private lateinit var wheelMinute: WheelPicker
    private lateinit var wheelSecond: WheelPicker
    private lateinit var wheelContainer: LinearLayout
    private lateinit var detailScroll: ScrollView
    private lateinit var detailList: LinearLayout
    private lateinit var tvActiveName: TextView
    private lateinit var tvActiveCum: TextView
    private lateinit var tvHint: TextView
    private lateinit var tagList: LinearLayout

    private val values = LinkedHashMap<String, Float>()      // 动作名 -> 本次值（个/总秒数/分钟数）
    private val units = LinkedHashMap<String, String>()      // 动作名 -> 单位
    private val weights = HashMap<String, Int>()             // 动作名 -> 负重kg（0 为自重）
    private val baseTotals = HashMap<String, Float>()        // 动作名 -> 今日已记录合计
    private val tagViews = HashMap<String, TextView>()       // 动作名 -> 标签视图
    private val pickedOrder = ArrayList<String>()             // 本次点选过的动作，按点选先后排序（用于染色）
    private val pinnedOrder = ArrayList<String>()             // 已固定排位的动作：点选即排在已固定动作之后，不再互相挤动
    private var activeName = ""
    private var detailMode = false                            // true：右侧显示该动作今日每组明细，false：显示滚轮输入

    // 点左侧「＋ 新增动作」进入动作设置页，返回后刷新标签并补进新动作
    private val addExerciseLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (WorkoutStore.loadExercises(prefs).isEmpty()) return@registerForActivityResult
        if (tagViews.isEmpty()) recreate() else reloadAfterConfig()
    }

    private fun isTimeUnit(unit: String) = unit == "秒" || unit == "分钟"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workout_log)
        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        date = intent.getStringExtra(EXTRA_DATE) ?: TimerService.todayStr()
        fromFloat = intent.getBooleanExtra(EXTRA_FROM_FLOAT, false)

        val exercises = WorkoutStore.loadExercises(prefs)
        // 今天已记录的动作排到最前（按当天第一次记录的时间先后），其余动作保持原顺序
        val recordedToday = ArrayList<String>()
        for (g in WorkoutStore.groupsOn(prefs, date)) {
            for (it in g.items) {
                if (it.value > 0f && !recordedToday.contains(it.name) &&
                    exercises.any { e -> e.name == it.name }) {
                    recordedToday.add(it.name)
                }
            }
        }
        val ordered = ArrayList<WorkoutStore.Exercise>()
        for (n in recordedToday) exercises.firstOrNull { it.name == n }?.let { ordered.add(it) }
        for (e in exercises) if (!recordedToday.contains(e.name)) ordered.add(e)
        // 今天已记录的动作视为已固定排位，之后点选的新动作排到它们后面，不会把已记录项挤走
        pinnedOrder.addAll(recordedToday)
        tagList = findViewById(R.id.tag_list)
        val btnSave = findViewById<Button>(R.id.btn_save_group)
        val tvEmpty = findViewById<TextView>(R.id.tv_empty)
        wheelContainer = findViewById(R.id.wheel_container)
        detailScroll = findViewById(R.id.detail_scroll)
        detailList = findViewById(R.id.detail_list)
        tvActiveName = findViewById(R.id.tv_active_name)
        tvActiveCum = findViewById(R.id.tv_active_cum)
        tvHint = findViewById(R.id.tv_hint)
        // 返回：不保存，按来源返回桌面（悬浮窗进入）或上一页（设置页/当天明细）
        findViewById<Button>(R.id.btn_back).setOnClickListener { returnToOrigin() }

        findViewById<TextView>(R.id.tv_title).text =
            if (date == TimerService.todayStr()) "记录本组运动" else "补录运动"
        findViewById<TextView>(R.id.tv_subtitle).text =
            "$date · 点左侧动作输入本次量，再点一次看今日每组明细"

        if (exercises.isEmpty()) {
            tvEmpty.visibility = TextView.VISIBLE
            findViewById<View>(R.id.wheel_area).visibility = TextView.GONE
            btnSave.text = "去添加动作"
            btnSave.setOnClickListener {
                addExerciseLauncher.launch(Intent(this, ExerciseConfigActivity::class.java))
            }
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
        }

        // 滚轮：个数单列 / 时间分+秒两列
        wheelSingle = WheelPicker(this).apply {
            minValue = 0; maxValue = MAX_VALUE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        wheelMinute = WheelPicker(this).apply {
            minValue = 0; maxValue = MAX_MINUTE; unit = "分"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { marginEnd = (4 * resources.displayMetrics.density).toInt() }
        }
        wheelSecond = WheelPicker(this).apply {
            minValue = 0; maxValue = SEC_INDEX_MAX; step = 5; unit = "秒"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        wheelContainer.addView(wheelSingle)
        wheelContainer.addView(wheelMinute)
        wheelContainer.addView(wheelSecond)

        wheelSingle.onValueChanged = { idx ->
            val name = activeName
            if (name.isNotEmpty() && !isTimeUnit(units[name] ?: "")) {
                values[name] = idx.toFloat()
                refreshAllTags()
                refreshWheelHeader()
            }
        }
        val onTimeChanged: (Int) -> Unit = {
            val name = activeName
            if (name.isNotEmpty() && isTimeUnit(units[name] ?: "")) {
                val totalSec = wheelMinute.value * 60 + wheelSecond.value * 5
                values[name] = if (units[name] == "秒") totalSec.toFloat() else totalSec / 60f
                refreshAllTags()
                refreshWheelHeader()
            }
        }
        wheelMinute.onValueChanged = onTimeChanged
        wheelSecond.onValueChanged = onTimeChanged

        buildTags(ordered)
        select(ordered.first().name, userPick = false)
        btnSave.setOnClickListener { save() }
    }

    /** 构建左侧动作标签（今天已记录的在前），末尾加「＋ 新增动作」入口 */
    private fun buildTags(ordered: List<WorkoutStore.Exercise>) {
        tagList.removeAllViews()
        tagViews.clear()
        for (e in ordered) {
            val tag = TextView(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(12, 10, 12, 10)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8 }
                setOnClickListener { onTagClick(e.name) }
            }
            tagViews[e.name] = tag
            tagList.addView(tag)
        }
        // 末尾加号：进入动作设置页新增项目
        val addBtn = TextView(this).apply {
            gravity = Gravity.CENTER
            setPadding(12, 12, 12, 12)
            text = "＋ 新增动作"
            textSize = 14f
            setTextColor(0xFF2E7D32.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8 }
            background = GradientDrawable().apply {
                setColor(0xFFF1F8E9.toInt())
                setStroke(2, 0xFFA5D6A7.toInt())
                cornerRadius = 10f
            }
            setOnClickListener {
                addExerciseLauncher.launch(Intent(this@WorkoutLogActivity, ExerciseConfigActivity::class.java))
            }
        }
        tagList.addView(addBtn)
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
        }
        baseTotals.clear()
        baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
        val recordedToday = ArrayList<String>()
        for (g in WorkoutStore.groupsOn(prefs, date)) {
            for (it in g.items) {
                if (it.value > 0f && !recordedToday.contains(it.name) &&
                    fresh.any { e -> e.name == it.name }) {
                    recordedToday.add(it.name)
                }
            }
        }
        val ordered = ArrayList<WorkoutStore.Exercise>()
        for (n in recordedToday) fresh.firstOrNull { it.name == n }?.let { ordered.add(it) }
        for (e in fresh) if (!recordedToday.contains(e.name)) ordered.add(e)
        buildTags(ordered)
        if (activeName.isEmpty() || !fresh.any { it.name == activeName }) {
            select(ordered.first().name, userPick = false)
        } else {
            refreshAllTags()
            refreshWheelHeader()
        }
    }

    /** 点击动作标签：点别的动作切到该动作的滚轮输入；再点一次当前动作，在「输入 / 今日每组明细」之间切换 */
    private fun onTagClick(name: String) {
        if (name == activeName) {
            // 明细 → 返回输入：只是切回滚轮，不算重新点选该动作
            if (detailMode) select(name, userPick = false) else showDetail()
        } else {
            select(name)
        }
    }

    /**
     * 切换当前动作：时间类显示分+秒双轮，个数类显示单轮，并恢复已填的值。
     * userPick=true 表示用户主动点选该动作（记入本次点选，填了值就染色）；
     * 初始默认选中 / 明细返回 / 保存后刷新等程序性切换传 false，预填值不会让标签变彩色。
     */
    private fun select(name: String, userPick: Boolean = true) {
        pinTag(name)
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
            var secIdx = ((totalSec % 60) / 5.0).roundToInt()   // 归到最近的 5 秒档
            if (secIdx > SEC_INDEX_MAX) { secIdx = 0; m += 1 } // 58~59 秒进位到下一分
            wheelMinute.setValue(m.coerceIn(0, MAX_MINUTE))
            wheelSecond.setValue(secIdx.coerceIn(0, SEC_INDEX_MAX))
        } else {
            wheelSingle.unit = unit
            wheelSingle.setValue(v.roundToInt().coerceIn(0, MAX_VALUE))
        }
        refreshAllTags()
        refreshWheelHeader()
    }

    /** 右侧从滚轮切换成该动作今日每组明细列表 */
    private fun showDetail() {
        detailMode = true
        wheelContainer.visibility = View.GONE
        detailScroll.visibility = View.VISIBLE
        refreshDetail()
    }

    /** 渲染当前动作今日每组明细：第 1 组、第 2 组……带时间；末尾提示本次未保存的量 */
    private fun refreshDetail() {
        detailList.removeAllViews()
        val name = activeName
        val unit = units[name] ?: ""
        val dp = resources.displayMetrics.density
        tvActiveName.text = "${label(name)} · 今日明细"

        val groups = WorkoutStore.groupsOn(prefs, date)
        var idx = 0
        var total = 0f
        for (g in groups) {
            val item = g.items.firstOrNull { it.name == name } ?: continue
            idx++
            total += item.value
            val row = buildDetailRow(
                title = "第 $idx 组",
                value = if (item.weight > 0) "${item.weight}kg · ${WorkoutStore.fmtValue(item.value)} ${item.unit}"
                        else "${WorkoutStore.fmtValue(item.value)} ${item.unit}",
                time = g.time,
                dp = dp
            )
            // 点某一组：直接弹键盘改这一组的数值，不用回滚轮页
            row.setOnClickListener { editGroupValue(g, item) }
            detailList.addView(row)
        }

        if (idx == 0) {
            val tv = TextView(this).apply {
                text = "今天还没有记录「$name」\n滑好数值点「保存这一组」后，这里会按组列出"
                textSize = 13f
                setTextColor(0xFF888888.toInt())
                gravity = Gravity.CENTER
                setPadding(0, (dp * 24).toInt(), 0, (dp * 8).toInt())
            }
            detailList.addView(tv)
        } else {
            val tvSum = TextView(this).apply {
                text = "共 $idx 组 · 合计 ${WorkoutStore.fmtValue(total)} $unit"
                textSize = 13f
                setTextColor(0xFF2E7D32.toInt())
                gravity = Gravity.CENTER
                setPadding(0, (dp * 8).toInt(), 0, 0)
            }
            detailList.addView(tvSum)
        }

        // 本次已填但还没保存的量：单独提示，不算进上面的明细
        val cur = values[name] ?: 0f
        if (cur > 0f) {
            val tvPending = TextView(this).apply {
                text = "本次已填 ${WorkoutStore.fmtValue(cur)} $unit（未保存，保存后计入第 ${idx + 1} 组）"
                textSize = 12f
                setTextColor(0xFFE65100.toInt())
                gravity = Gravity.CENTER
                setPadding(0, (dp * 8).toInt(), 0, 0)
            }
            detailList.addView(tvPending)
        }

        tvActiveCum.text = "今日已记 ${WorkoutStore.fmtValue(total)} $unit · 共 $idx 组"
        tvHint.text = "点某一组可直接改数值 · 再点一次「$name」返回滚轮输入"
    }

    /** 点击明细里的某一组：弹键盘修改该组数值，确定后写回记录并刷新明细与今日累计 */
    private fun editGroupValue(group: WorkoutStore.WorkoutGroup, item: WorkoutStore.WorkoutItem) {
        val dp = resources.displayMetrics.density
        val isTime = isTimeUnit(item.unit)
        val edit = EditText(this).apply {
            inputType = if (isTime) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        else InputType.TYPE_CLASS_NUMBER
            setText(WorkoutStore.fmtValue(item.value))
            setSelection(text.length)
            textSize = 20f
            gravity = Gravity.CENTER
            hint = "单位：${item.unit}"
            setPadding(0, (dp * 8).toInt(), 0, (dp * 8).toInt())
        }
        val box = FrameLayout(this).apply {
            setPadding((dp * 24).toInt(), (dp * 4).toInt(), (dp * 24).toInt(), 0)
            addView(edit, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("修改第 ${group.time} 这一组 · ${item.name}")
            .setView(box)
            .setNeutralButton("删除", null)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            // 删除键标红，点后二次确认，避免误触丢数据
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                setTextColor(0xFFD32F2F.toInt())
                setOnClickListener { confirmRemoveGroupItem(group, item, dialog) }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = edit.text.toString().trim().toFloatOrNull()
                if (v == null || v <= 0f) {
                    Toast.makeText(this, "请输入大于 0 的数字", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (WorkoutStore.updateItemValue(prefs, group.id, item.name, v)) {
                    baseTotals.clear()
                    baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
                    refreshAllTags()
                    refreshDetail()
                    Toast.makeText(this, "已改为 ${WorkoutStore.fmtValue(v)} ${item.unit}", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "没找到这一组记录", Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    /** 删除确认：删掉这一组里当前动作的记录（该组删空则整组移除） */
    private fun confirmRemoveGroupItem(
        group: WorkoutStore.WorkoutGroup,
        item: WorkoutStore.WorkoutItem,
        editDialog: AlertDialog
    ) {
        AlertDialog.Builder(this)
            .setTitle("删除这一组？")
            .setMessage("将删除 ${group.time} 这组里的「${item.name} ${WorkoutStore.fmtValue(item.value)} ${item.unit}」，删除后无法恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                if (WorkoutStore.removeItemFromGroup(prefs, group.id, item.name)) {
                    baseTotals.clear()
                    baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
                    refreshAllTags()
                    refreshDetail()
                    Toast.makeText(this, "已删除这一组", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "没找到这一组记录", Toast.LENGTH_SHORT).show()
                }
                editDialog.dismiss()
            }
            .show()
    }

    /** 明细列表的一行：左「第 N 组」+ 时间，右数值 */
    private fun buildDetailRow(title: String, value: String, time: String, dp: Float): View {
        val row = LinearLayout(this).apply {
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
        val left = TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF333333.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        val tvValue = TextView(this).apply {
            text = value
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF1B5E20.toInt())
            gravity = Gravity.END
        }
        val tvTime = TextView(this).apply {
            text = if (time.isNotEmpty()) "$time · 点改" else "点此修改"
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

    /**
     * 固定排位：首次点选的动作追加到「已固定区」末尾（第 1 个点选排第 1 行、第 2 个排第 2 行……），
     * 之后点别的动作不会把已排好的挤下去；已固定过的再次点击不再移动。顺序持久化，下次打开保持。
     */
    private fun pinTag(name: String) {
        val tag = tagViews[name] ?: return
        if (pinnedOrder.contains(name)) return
        val target = pinnedOrder.size
        val curIdx = tagList.indexOfChild(tag)
        if (curIdx != target) {
            val lp = tag.layoutParams
            tagList.removeView(tag)
            tagList.addView(tag, target, lp)
            WorkoutStore.pinExerciseAt(prefs, name, target)
        }
        pinnedOrder.add(name)
    }

    /** 动作显示名：负重动作带上重量，如「哑铃深蹲 10kg（个）」 */
    private fun label(name: String): String {
        val unit = units[name] ?: ""
        val w = weights[name] ?: 0
        return if (w > 0) "$name ${w}kg（$unit）" else "$name（$unit）"
    }

    /**
     * 有记录：今天已记 > 0（保存过的），或者本次主动点选并填了值（待保存）。
     * 只是预填了上次值、今天还没做的动作不算有记录，保持白色背景。
     */
    private fun hasRecord(name: String): Boolean =
        (baseTotals[name] ?: 0f) > 0f ||
            (pickedOrder.contains(name) && (values[name] ?: 0f) > 0f)

    /** 有记录的动作列表：本次点选过的按点选顺序在前，其余按标签顺序补上（颜色按此顺序紧凑分配） */
    private fun coloredOrder(): List<String> {
        val res = ArrayList<String>()
        for (n in pickedOrder) if (hasRecord(n)) res.add(n)
        for (n in tagViews.keys) if (hasRecord(n) && !res.contains(n)) res.add(n)
        return res
    }

    private fun refreshTag(name: String) {
        val tag = tagViews[name] ?: return
        val cur = values[name] ?: 0f
        val saved = baseTotals[name] ?: 0f
        val selected = name == activeName
        // 「今日已记」只算已保存的记录（与日历/周汇总同口径），不把本次未保存的值提前加进去
        tag.text = "${label(name)}\n本次 ${WorkoutStore.fmtValue(cur)} · 今日已记 ${WorkoutStore.fmtValue(saved)}"
        // 只要「本次值 > 0」或「今日已记 > 0」就上色；完全没记录的保持白色
        // 颜色按有记录动作的先后紧凑分配（第 1 个淡红、第 2 个淡绿…）
        val idx = if (hasRecord(name)) coloredOrder().indexOf(name) else -1
        val bgColor = if (idx >= 0) PICK_COLORS[idx % PICK_COLORS.size] else 0xFFFFFFFF.toInt()
        tag.background = tagBg(selected, bgColor)
        tag.setTextColor(if (selected) 0xFF1B5E20.toInt() else 0xFF333333.toInt())
    }

    private fun refreshAllTags() {
        for (key in tagViews.keys) refreshTag(key)
    }

    private fun refreshWheelHeader() {
        if (detailMode) return   // 明细模式下标题/累计由 refreshDetail 负责
        val unit = units[activeName] ?: ""
        val cur = values[activeName] ?: 0f
        val saved = baseTotals[activeName] ?: 0f
        tvActiveName.text = label(activeName)
        // 已记录数与日历/周汇总一致；本次待保存的量单独标出「保存后」
        tvActiveCum.text = if (cur > 0f)
            "今日已记 ${WorkoutStore.fmtValue(saved)} $unit · 保存后 ${WorkoutStore.fmtValue(saved + cur)} $unit"
        else "今日已记 ${WorkoutStore.fmtValue(saved)} $unit"
        tvHint.text = "上下滑动选本次 · 0 表示没做 · 再点动作看今日明细"
    }

    private fun tagBg(selected: Boolean, bgColor: Int) = GradientDrawable().apply {
        setColor(bgColor)
        setStroke(if (selected) 3 else 2, if (selected) 0xFF4CAF50.toInt() else 0xFFE0E0E0.toInt())
        cornerRadius = 10f
    }

    /** 离开记录页：从悬浮窗进入的回桌面，其余来源 finish 返回上一页（设置页 / 当天明细） */
    private fun returnToOrigin() {
        if (fromFloat) {
            try {
                startActivity(Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
        }
        finish()
    }

    private fun save() {
        val items = mutableListOf<WorkoutStore.WorkoutItem>()
        // 只保存本次点选过的动作：预填了上次值但没点选的动作视为本次没做，不混进这一组
        for (name in pickedOrder) {
            val v = values[name] ?: 0f
            if (v > 0f) items.add(WorkoutStore.WorkoutItem(name, units[name] ?: "", v, weights[name] ?: 0))
        }
        // 允许 0 保存：未填动作量时也记一组（空组）
        WorkoutStore.addGroup(prefs, date, WorkoutStore.nowTime(), items)
        Toast.makeText(
            this,
            if (items.isEmpty()) "已记录一组（未填动作量），可继续记录下一组"
            else "已记录一组（${items.size} 个动作），可继续记录下一组",
            Toast.LENGTH_SHORT
        ).show()
        // 保存后留在本页继续录下一组（一次休息常做多个动作）：
        // 重算「今日已记」，把刚保存的动作本次值清零；其余动作保留预填值，点选时仍恢复上次值
        baseTotals.clear()
        baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
        for (name in pickedOrder) values[name] = 0f
        pickedOrder.clear()
        select(activeName, userPick = false)
    }

    /** 系统返回键与底部「返回」一致：不保存，按来源回桌面（悬浮窗进入）或上一页 */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        returnToOrigin()
    }
}
