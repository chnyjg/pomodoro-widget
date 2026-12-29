package com.example.pomodoro

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 记录一组运动：动作清单全列出，左侧上下滑动选本次量，右侧实时显示今日累计 */
class WorkoutLogActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "workout_date"
        private const val MAX_VALUE = 999   // 单组单个动作上限，覆盖个数/秒/分钟
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var date: String
    private val pickers = LinkedHashMap<String, Pair<NumberPicker, String>>()  // 动作名 -> (滚轮, 单位)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workout_log)
        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        date = intent.getStringExtra(EXTRA_DATE) ?: TimerService.todayStr()

        val exercises = WorkoutStore.loadExercises(prefs)
        val container = findViewById<LinearLayout>(R.id.list_items)
        val btnSave = findViewById<Button>(R.id.btn_save_group)
        val tvEmpty = findViewById<TextView>(R.id.tv_empty)

        findViewById<TextView>(R.id.tv_title).text =
            if (date == TimerService.todayStr()) "记录本组运动" else "补录运动"
        findViewById<TextView>(R.id.tv_subtitle).text =
            "$date · 上下滑动填本次，右侧为今日累计（含本次）"

        if (exercises.isEmpty()) {
            tvEmpty.visibility = TextView.VISIBLE
            btnSave.text = "去添加动作"
            btnSave.setOnClickListener {
                startActivity(Intent(this, ExerciseConfigActivity::class.java))
                finish()
            }
            return
        }

        // 表头
        container.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 0, 12, 6)
            addView(TextView(this@WorkoutLogActivity).apply {
                text = "动作"
                textSize = 12f
                setTextColor(0xFF888888.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@WorkoutLogActivity).apply {
                text = "本次 ↕"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(0xFF2E7D32.toInt())
                layoutParams = LinearLayout.LayoutParams(96, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            addView(TextView(this@WorkoutLogActivity).apply {
                text = "今日累计"
                textSize = 12f
                gravity = Gravity.END
                setTextColor(0xFF888888.toInt())
                layoutParams = LinearLayout.LayoutParams(88, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
        })

        val baseTotals = WorkoutStore.dayTotals(prefs, date)

        for (e in exercises) {
            val base = baseTotals[e.name] ?: 0f
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(0xFFFFFFFF.toInt())
                setPadding(12, 0, 12, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 6 }
            }
            row.addView(TextView(this).apply {
                text = "${e.name}（${e.unit}）"
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })

            val picker = NumberPicker(this).apply {
                minValue = 0
                maxValue = MAX_VALUE
                value = 0
                wrapSelectorWheel = false          // 到顶/到底不循环，避免滑过头绕回 0
                descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS  // 不弹键盘
            }
            pickers[e.name] = picker to e.unit
            row.addView(picker, LinearLayout.LayoutParams(96, 116))

            val tvCum = TextView(this).apply {
                textSize = 14f
                gravity = Gravity.END
                setTextColor(0xFF2E7D32.toInt())
                text = "${WorkoutStore.fmtValue(base)} ${e.unit}"
                layoutParams = LinearLayout.LayoutParams(88, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            picker.setOnValueChangedListener { _, _, newVal ->
                tvCum.text = "${WorkoutStore.fmtValue(base + newVal)} ${e.unit}"
            }
            row.addView(tvCum)
            container.addView(row)
        }

        btnSave.setOnClickListener { save() }
    }

    private fun save() {
        val items = mutableListOf<WorkoutStore.WorkoutItem>()
        for ((name, pair) in pickers) {
            val (picker, unit) = pair
            val v = picker.value.toFloat()
            if (v > 0f) items.add(WorkoutStore.WorkoutItem(name, unit, v))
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
