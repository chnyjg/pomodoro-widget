package com.example.pomodoro

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Calendar

/** 番茄日历：按日期展示每天完成的番茄数与运动组数，可前后翻月、点某天看明细 */
class CalendarActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var grid: GridView
    private lateinit var tvMonth: TextView
    private lateinit var tvTotal: TextView
    private lateinit var weekSummary: LinearLayout
    private var year = 0
    private var month = 0          // Calendar 月份，0~11
    private var cells = listOf<Cell>()
    private var todayKey = ""

    data class Cell(
        val key: String, val day: Int,
        val count: Int, val workouts: Int, val isCurrentMonth: Boolean
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_calendar)

        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        grid = findViewById(R.id.calendar_grid)
        tvMonth = findViewById(R.id.tv_month)
        tvTotal = findViewById(R.id.tv_month_total)
        weekSummary = findViewById(R.id.week_summary)

        val now = Calendar.getInstance()
        year = now.get(Calendar.YEAR)
        month = now.get(Calendar.MONTH)
        todayKey = TimerService.todayStr()

        findViewById<Button>(R.id.btn_prev_month).setOnClickListener { shiftMonth(-1) }
        findViewById<Button>(R.id.btn_next_month).setOnClickListener { shiftMonth(1) }

        grid.adapter = CellAdapter()
        grid.setOnItemClickListener { _, _, position, _ ->
            val c = cells[position]
            if (!c.isCurrentMonth) return@setOnItemClickListener
            startActivity(Intent(this, WorkoutDayActivity::class.java).apply {
                putExtra(WorkoutDayActivity.EXTRA_DATE, c.key)
            })
        }

        render()
    }

    private fun shiftMonth(delta: Int) {
        val c = Calendar.getInstance()
        c.set(year, month + delta, 1)
        year = c.get(Calendar.YEAR)
        month = c.get(Calendar.MONTH)
        render()
    }

    private fun render() {
        tvMonth.text = "${year}年${month + 1}月"
        todayKey = TimerService.todayStr()
        val list = mutableListOf<Cell>()

        val first = Calendar.getInstance().apply { set(year, month, 1) }
        // 周一为每周起始：Calendar 的 DAY_OF_WEEK 周日=1，转成周一=0
        val firstDayOfWeek = (first.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val daysInMonth = first.getActualMaximum(Calendar.DAY_OF_MONTH)

        // 前置空格（用空 key 占位，不显示、不可点）
        repeat(firstDayOfWeek) { list.add(Cell("", 0, 0, 0, false)) }
        var total = 0
        for (d in 1..daysInMonth) {
            val key = String.format("%04d-%02d-%02d", year, month + 1, d)
            val count = TimerService.tomatoesOn(prefs, key)
            val workouts = WorkoutStore.groupsOn(prefs, key).size
            total += count
            list.add(Cell(key, d, count, workouts, true))
        }
        cells = list
        tvTotal.text = "本月共 $total 个番茄"
        (grid.adapter as CellAdapter).notifyDataSetChanged()

        // 本周运动汇总（按今天所在周，与翻月无关）
        weekSummary.removeAllViews()
        WorkoutDayActivity.appendWeekSummary(this, prefs, todayKey, weekSummary)
    }

    private inner class CellAdapter : BaseAdapter() {
        private val inflater = LayoutInflater.from(this@CalendarActivity)
        override fun getCount() = cells.size
        override fun getItem(position: Int) = cells[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: inflater.inflate(R.layout.calendar_cell, parent, false)
            val c = cells[position]
            val tvDay = v.findViewById<TextView>(R.id.tv_day)
            val tvCount = v.findViewById<TextView>(R.id.tv_count)
            val tvWorkout = v.findViewById<TextView>(R.id.tv_workout)
            if (!c.isCurrentMonth) {
                tvDay.text = ""
                tvCount.text = ""
                tvWorkout.text = ""
                v.setBackgroundColor(0x00000000)
                v.isClickable = false
            } else {
                tvDay.text = c.day.toString()
                tvCount.text = if (c.count > 0) "🍅${c.count}" else ""
                tvWorkout.text = if (c.workouts > 0) "💪${c.workouts}" else ""
                // 今天高亮，有番茄的日期数字加粗变红
                if (c.key == todayKey) {
                    v.setBackgroundColor(0xFFE8F5E9.toInt())
                } else {
                    v.setBackgroundColor(0xFFFFFFFF.toInt())
                }
                tvDay.setTextColor(if (c.count > 0) 0xFFE54B4B.toInt() else 0xFF333333.toInt())
                v.isClickable = true
            }
            return v
        }
    }
}
