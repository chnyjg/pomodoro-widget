package com.example.pomodoro

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity

/** 外部入口（悬浮窗木鱼 / 日历补录）的运动记录页：内容与「运动」标签共用 WorkoutLogController */
class WorkoutLogActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "workout_date"
        const val EXTRA_FROM_FLOAT = "from_float"   // 从桌面悬浮窗木鱼进入：保存后直接回桌面
    }

    private lateinit var controller: WorkoutLogController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workout_log)
        val prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        val date = intent.getStringExtra(EXTRA_DATE) ?: TimerService.todayStr()
        val fromFloat = intent.getBooleanExtra(EXTRA_FROM_FLOAT, false)
        controller = WorkoutLogController(this, findViewById(android.R.id.content), prefs, date)
        findViewById<Button>(R.id.btn_back).setOnClickListener { returnToOrigin(fromFloat) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == WorkoutLogController.REQ_EXERCISE) controller.onExerciseConfigResult()
    }

    /** 离开记录页：从悬浮窗进入的回桌面，其余来源 finish 返回上一页（当天明细） */
    private fun returnToOrigin(fromFloat: Boolean) {
        if (fromFloat) {
            try {
                startActivity(Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
        }
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        returnToOrigin(intent.getBooleanExtra(EXTRA_FROM_FLOAT, false))
    }
}
