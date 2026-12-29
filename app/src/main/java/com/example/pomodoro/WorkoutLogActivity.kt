package com.example.pomodoro

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 记录一组运动：左侧动作标签，点选后右侧整块大滚轮输入本次量，实时显示今日累计。
 * 滚轮独占右侧区域、不嵌在 ScrollView 内，避免垂直手势被抢导致滑不动。
 */
class WorkoutLogActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "workout_date"
        private const val MAX_VALUE = 999   // 单组单个动作上限，覆盖个数/秒/分钟
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var date: String
    private lateinit var wheel: NumberPicker
    private lateinit var tvActiveName: TextView
    private lateinit var tvActiveCum: TextView

    private val values = LinkedHashMap<String, Int>()        // 动作名 -> 本次填的数
    private val units = LinkedHashMap<String, String>()      // 动作名 -> 单位
    private val baseTotals = HashMap<String, Float>()        // 动作名 -> 今日已记录合计
    private val tagViews = HashMap<String, TextView>()       // 动作名 -> 标签视图
    private var activeName = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workout_log)
        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        date = intent.getStringExtra(EXTRA_DATE) ?: TimerService.todayStr()

        val exercises = WorkoutStore.loadExercises(prefs)
        val tagList = findViewById<LinearLayout>(R.id.tag_list)
        val btnSave = findViewById<Button>(R.id.btn_save_group)
        val tvEmpty = findViewById<TextView>(R.id.tv_empty)
        wheel = findViewById(R.id.np_value)
        tvActiveName = findViewById(R.id.tv_active_name)
        tvActiveCum = findViewById(R.id.tv_active_cum)

        findViewById<TextView>(R.id.tv_title).text =
            if (date == TimerService.todayStr()) "记录本组运动" else "补录运动"
        findViewById<TextView>(R.id.tv_subtitle).text =
            "$date · 点左侧动作，在右侧上下滑动填本次量"

        if (exercises.isEmpty()) {
            tvEmpty.visibility = TextView.VISIBLE
            findViewById<View>(R.id.wheel_area).visibility = TextView.GONE
            btnSave.text = "去添加动作"
            btnSave.setOnClickListener {
                startActivity(Intent(this, ExerciseConfigActivity::class.java))
                finish()
            }
            return
        }

        baseTotals.putAll(WorkoutStore.dayTotals(prefs, date))
        for (e in exercises) {
            values[e.name] = 0
            units[e.name] = e.unit
        }

        // 大滚轮：放大字号与分隔线，禁用循环与键盘
        wheel.apply {
            minValue = 0
            maxValue = MAX_VALUE
            wrapSelectorWheel = false
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
            setSelectionDividerHeight(2)
            if (Build.VERSION.SDK_INT >= 29) setTextSize(28f)
        }

        // 动作标签
        for (e in exercises) {
            val tag = TextView(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(12, 10, 12, 10)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8 }
                setOnClickListener { select(e.name) }
            }
            tagViews[e.name] = tag
            tagList.addView(tag)
        }

        wheel.setOnValueChangedListener { _, _, newVal ->
            if (activeName.isEmpty()) return@setOnValueChangedListener
            values[activeName] = newVal
            refreshTag(activeName)
            refreshWheelHeader()
        }

        select(exercises.first().name)
        btnSave.setOnClickListener { save() }
    }

    /** 切换当前动作：滚轮显示该动作已填的值，并显示对应单位与今日累计 */
    private fun select(name: String) {
        activeName = name
        applyUnitLabels(units[name] ?: "")
        wheel.value = values[name] ?: 0
        for (key in tagViews.keys) refreshTag(key)
        refreshWheelHeader()
    }

    /** 滚轮上的数字带单位一起显示，如「12 个」「180 秒」 */
    private fun applyUnitLabels(unit: String) {
        wheel.displayedValues = Array(MAX_VALUE + 1) { "$it $unit" }
    }

    private fun refreshTag(name: String) {
        val tag = tagViews[name] ?: return
        val unit = units[name] ?: ""
        val cur = values[name] ?: 0
        val cum = (baseTotals[name] ?: 0f) + cur
        val selected = name == activeName
        tag.text = "$name（$unit）\n本次 ${WorkoutStore.fmtValue(cur.toFloat())} · 今日 ${WorkoutStore.fmtValue(cum)}"
        tag.background = tagBg(selected)
        tag.setTextColor(if (selected) 0xFF1B5E20.toInt() else 0xFF333333.toInt())
    }

    private fun refreshWheelHeader() {
        val unit = units[activeName] ?: ""
        val cur = values[activeName] ?: 0
        val cum = (baseTotals[activeName] ?: 0f) + cur
        tvActiveName.text = "$activeName（$unit）"
        tvActiveCum.text = "今日累计：${WorkoutStore.fmtValue(cum)} $unit"
    }

    private fun tagBg(selected: Boolean) = GradientDrawable().apply {
        setColor(if (selected) 0xFFE8F5E9.toInt() else 0xFFFFFFFF.toInt())
        setStroke(2, if (selected) 0xFF4CAF50.toInt() else 0xFFE0E0E0.toInt())
        cornerRadius = 10f
    }

    private fun save() {
        val items = mutableListOf<WorkoutStore.WorkoutItem>()
        for ((name, v) in values) {
            if (v > 0) items.add(WorkoutStore.WorkoutItem(name, units[name] ?: "", v.toFloat()))
        }
        if (items.isEmpty()) {
            Toast.makeText(this, "上下滑动至少填一项再保存", Toast.LENGTH_SHORT).show()
            return
        }
        WorkoutStore.addGroup(prefs, date, WorkoutStore.nowTime(), items)
        Toast.makeText(this, "已记录一组（${items.size} 个动作）", Toast.LENGTH_SHORT).show()
        finish()
    }
}
