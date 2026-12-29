package com.example.pomodoro

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 记录一组运动：把配置好的动作全列出，只填本次做的数字 */
class WorkoutLogActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "workout_date"
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var date: String
    private val inputs = LinkedHashMap<String, Pair<EditText, String>>()  // 动作名 -> (输入框, 单位)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workout_log)
        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        date = intent.getStringExtra(EXTRA_DATE) ?: TimerService.todayStr()

        val exercises = WorkoutStore.loadExercises(prefs)
        val container = findViewById<LinearLayout>(R.id.list_items)
        val btnSave = findViewById<Button>(R.id.btn_save_group)
        val tvEmpty = findViewById<TextView>(R.id.tv_empty)

        if (date == TimerService.todayStr()) {
            findViewById<TextView>(R.id.tv_title).text = "记录本组运动"
            findViewById<TextView>(R.id.tv_subtitle).text = "$date · 只填这次做的，没做的留空"
        } else {
            findViewById<TextView>(R.id.tv_title).text = "补录运动"
            findViewById<TextView>(R.id.tv_subtitle).text = "$date · 只填这组做的，没做的留空"
        }

        if (exercises.isEmpty()) {
            tvEmpty.visibility = TextView.VISIBLE
            btnSave.setOnClickListener {
                startActivity(Intent(this, ExerciseConfigActivity::class.java))
                finish()
            }
            btnSave.text = "去添加动作"
            return
        }

        for (e in exercises) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(0xFFFFFFFF.toInt())
                setPadding(14, 0, 12, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 6 }
            }
            row.addView(TextView(this).apply {
                text = "${e.name}（${e.unit}）"
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val et = EditText(this).apply {
                hint = "0"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                textSize = 16f
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(110, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            inputs[e.name] = et to e.unit
            row.addView(et)
            container.addView(row)
        }

        btnSave.setOnClickListener { save() }
    }

    private fun save() {
        val items = mutableListOf<WorkoutStore.WorkoutItem>()
        for ((name, pair) in inputs) {
            val (et, unit) = pair
            val v = et.text.toString().trim().toFloatOrNull() ?: continue
            if (v > 0f) items.add(WorkoutStore.WorkoutItem(name, unit, v))
        }
        if (items.isEmpty()) {
            Toast.makeText(this, "至少填一项才保存", Toast.LENGTH_SHORT).show()
            return
        }
        WorkoutStore.addGroup(prefs, date, WorkoutStore.nowTime(), items)
        Toast.makeText(this, "已记录一组（${items.size} 个动作）", Toast.LENGTH_SHORT).show()
        finish()
    }
}
