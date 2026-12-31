package com.example.pomodoro

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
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
        val weightUnitSpinner = findViewById<Spinner>(R.id.spinner_weight_unit)
        weightUnitSpinner.adapter = weightUnitAdapter()

        findViewById<Button>(R.id.btn_add).setOnClickListener {
            val name = findViewById<EditText>(R.id.et_name).text.toString().trim()
            if (name.isEmpty()) return@setOnClickListener
            val unit = WorkoutStore.UNITS[spinner.selectedItemPosition.coerceIn(0, WorkoutStore.UNITS.size - 1)]
            val weightUnit = WorkoutStore.WEIGHT_UNITS[
                weightUnitSpinner.selectedItemPosition.coerceIn(0, WorkoutStore.WEIGHT_UNITS.size - 1)
            ]
            val weight = findViewById<EditText>(R.id.et_weight).text.toString().trim()
                .toIntOrNull()?.coerceAtLeast(0) ?: 0
            val entry = WorkoutStore.Exercise(name, unit, weight, weightUnit)
            // 同名动作只保留最后一次设置的那一条，原地替换、不新增第二项，位置不变
            val idx = exercises.indexOfFirst { it.name == name }
            val oldUnit = if (idx >= 0) exercises[idx].weightUnit else null
            val next = if (idx >= 0) exercises.toMutableList().also { it[idx] = entry } else exercises + entry
            WorkoutStore.saveExercises(prefs, next)
            if (oldUnit != null && oldUnit != weightUnit) {
                WorkoutStore.syncWeightUnitInLog(prefs, name, weightUnit)
            }
            render()
            findViewById<EditText>(R.id.et_name).text.clear()
            findViewById<EditText>(R.id.et_weight).text.clear()
        }

        findViewById<Button>(R.id.btn_done).setOnClickListener { finish() }
        render()
    }

    private fun render() {
        exercises = WorkoutStore.loadExercises(prefs)
        listContainer.removeAllViews()
        if (exercises.isEmpty()) return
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
                val w = WorkoutStore.fmtWeight(e.weight, e.weightUnit)
                text = WorkoutStore.styledLabel(
                    this@ExerciseConfigActivity, e.name, w,
                    nameColor = 0xFF1A1A1A.toInt(), subColor = 0xFF777777.toInt(),
                    nameSp = 16f, subSp = 13f
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = e.unit
                textSize = 13f
                setTextColor(0xFF666666.toInt())
                setPadding(0, 0, 8, 0)
            })
            row.addView(Button(this).apply {
                text = "编辑"
                textSize = 13f
                setOnClickListener { showEditDialog(e) }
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

    private fun weightUnitAdapter() =
        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, WorkoutStore.WEIGHT_UNITS)

    /** 编辑已有动作的单位与负重重量（已有动作如"有氧爬楼"可把单位改成"层"） */
    private fun showEditDialog(e: WorkoutStore.Exercise) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@ExerciseConfigActivity, android.R.layout.simple_spinner_dropdown_item, WorkoutStore.UNITS)
            setSelection(WorkoutStore.UNITS.indexOf(e.unit).coerceAtLeast(0))
        }
        val weightUnitSpinner = Spinner(this).apply {
            adapter = weightUnitAdapter()
            setSelection(WorkoutStore.WEIGHT_UNITS.indexOf(e.weightUnit).coerceAtLeast(0))
        }
        val etWeight = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(if (e.weight > 0) e.weight.toString() else "")
        }
        container.addView(TextView(this).apply {
            text = "计量单位"
            textSize = 13f
            setTextColor(0xFF666666.toInt())
        })
        container.addView(spinner)
        container.addView(TextView(this).apply {
            text = "负重重量"
            textSize = 13f
            setTextColor(0xFF666666.toInt())
            setPadding(0, 12, 0, 0)
        })
        container.addView(etWeight)
        container.addView(weightUnitSpinner)

        AlertDialog.Builder(this)
            .setTitle(e.name)
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val unit = WorkoutStore.UNITS[spinner.selectedItemPosition.coerceIn(0, WorkoutStore.UNITS.size - 1)]
                val weightUnit = WorkoutStore.WEIGHT_UNITS[
                    weightUnitSpinner.selectedItemPosition.coerceIn(0, WorkoutStore.WEIGHT_UNITS.size - 1)
                ]
                val weight = etWeight.text.toString().trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
                val next = exercises.map {
                    if (it.name == e.name) WorkoutStore.Exercise(it.name, unit, weight, weightUnit) else it
                }
                WorkoutStore.saveExercises(prefs, next)
                if (e.weightUnit != weightUnit) {
                    WorkoutStore.syncWeightUnitInLog(prefs, e.name, weightUnit)
                }
                render()
            }
            .show()
    }
}
