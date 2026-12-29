package com.example.pomodoro

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 自选运动动作与单位管理 */
class ExerciseConfigActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var listContainer: LinearLayout
    private var exercises = listOf<WorkoutStore.Exercise>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_exercise_config)
        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        listContainer = findViewById(R.id.list_exercises)

        val spinner = findViewById<Spinner>(R.id.spinner_unit)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, WorkoutStore.UNITS)

        findViewById<Button>(R.id.btn_add).setOnClickListener {
            val name = findViewById<EditText>(R.id.et_name).text.toString().trim()
            if (name.isEmpty()) {
                Toast.makeText(this, "请先填动作名称", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (exercises.any { it.name == name }) {
                Toast.makeText(this, "「$name」已经在列表里了", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val unit = WorkoutStore.UNITS[spinner.selectedItemPosition.coerceIn(0, WorkoutStore.UNITS.size - 1)]
            val next = exercises + WorkoutStore.Exercise(name, unit)
            WorkoutStore.saveExercises(prefs, next)
            render()
            findViewById<EditText>(R.id.et_name).text.clear()
        }

        findViewById<Button>(R.id.btn_done).setOnClickListener { finish() }
        render()
    }

    private fun render() {
        exercises = WorkoutStore.loadExercises(prefs)
        listContainer.removeAllViews()
        if (exercises.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "暂无动作，请在下方添加"
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 24, 0, 24)
            })
            return
        }
        for (e in exercises) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(0xFFFFFFFF.toInt())
                setPadding(16, 0, 8, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 6 }
            }
            row.addView(TextView(this).apply {
                text = e.name
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = "单位：${e.unit}"
                textSize = 13f
                setTextColor(0xFF666666.toInt())
            })
            row.addView(Button(this).apply {
                text = "删除"
                textSize = 13f
                setOnClickListener {
                    WorkoutStore.saveExercises(prefs, exercises.filter { it.name != e.name })
                    render()
                }
            })
            listContainer.addView(row)
        }
    }
}
