package com.example.pomodoro

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 某天的运动明细：当天番茄数、本周汇总、当天每一组的动作与量，可删除或补录 */
class WorkoutDayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DATE = "workout_date"

        /** 往容器里追加一块「本周运动汇总」，日历页与详情页共用 */
        fun appendWeekSummary(
            context: Context,
            prefs: SharedPreferences,
            date: String,
            container: LinearLayout
        ) {
            val s = WorkoutStore.weekSummary(prefs, date)
            val (start, end) = WorkoutStore.weekRange(date)
            container.addView(card(context).apply {
                addView(TextView(context).apply {
                    text = "本周运动（${start.substring(5)} ~ ${end.substring(5)}）"
                    textSize = 16f
                    setTextColor(0xFF2E7D32.toInt())
                    setPadding(0, 0, 0, 8)
                })
                addView(TextView(context).apply {
                    text = "共 ${s.groupCount} 组"
                    textSize = 15f
                    setTextColor(0xFF333333.toInt())
                    setPadding(0, 0, 0, 6)
                })
                if (s.totals.isEmpty()) {
                    addView(TextView(context).apply {
                        text = if (s.groupCount > 0) "本周记录了 ${s.groupCount} 组，均未填动作量"
                               else "本周还没有运动记录"
                        textSize = 13f
                        setTextColor(0xFF888888.toInt())
                    })
                } else {
                    for (it in s.totals) {
                        addView(TextView(context).apply {
                            val w = if (it.weight > 0) " ${it.weight}kg" else ""
                            text = "${it.name}$w  ${WorkoutStore.fmtValue(it.value)} ${it.unit}"
                            textSize = 14f
                            setTextColor(0xFF444444.toInt())
                            setPadding(0, 2, 0, 2)
                        })
                    }
                }
            })
        }

        fun card(context: Context) = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(14, 12, 14, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
        }
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var date: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_workout_day)
        prefs = getSharedPreferences(TimerService.PREF, Context.MODE_PRIVATE)
        date = intent.getStringExtra(EXTRA_DATE) ?: TimerService.todayStr()

        findViewById<TextView>(R.id.tv_day_title).text = "${date.substring(5)} 运动记录"
        val container = findViewById<LinearLayout>(R.id.container)

        // 当天番茄数
        val tomatoes = TimerService.tomatoesOn(prefs, date)
        val groups = WorkoutStore.groupsOn(prefs, date)
        container.addView(card(this).apply {
            addView(TextView(this@WorkoutDayActivity).apply {
                text = "🍅 番茄 $tomatoes 个    💪 运动 ${groups.size} 组"
                textSize = 16f
                setTextColor(0xFF333333.toInt())
            })
        })

        // 本周汇总
        appendWeekSummary(this, prefs, date, container)

        // 当天各组明细
        if (groups.isEmpty()) {
            container.addView(card(this).apply {
                addView(TextView(this@WorkoutDayActivity).apply {
                    text = "这天还没有运动记录，点下方按钮补录"
                    textSize = 14f
                    setTextColor(0xFF888888.toInt())
                })
            })
        } else {
            groups.forEachIndexed { idx, g ->
                container.addView(card(this).apply {
                    val head = LinearLayout(this@WorkoutDayActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    head.addView(TextView(this@WorkoutDayActivity).apply {
                        text = "第 ${idx + 1} 组  ${g.time}"
                        textSize = 15f
                        setTextColor(0xFF2E7D32.toInt())
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    head.addView(Button(this@WorkoutDayActivity).apply {
                        text = "删除"
                        textSize = 12f
                        setOnClickListener {
                            WorkoutStore.deleteGroup(prefs, g.id)
                            Toast.makeText(this@WorkoutDayActivity, "已删除第 ${idx + 1} 组", Toast.LENGTH_SHORT).show()
                            recreate()
                        }
                    })
                    addView(head)
                    if (g.items.isEmpty()) {
                        addView(TextView(this@WorkoutDayActivity).apply {
                            text = "  （未填动作量）"
                            textSize = 14f
                            setTextColor(0xFF888888.toInt())
                            setPadding(0, 2, 0, 2)
                        })
                    } else {
                        for (it in g.items) {
                            addView(TextView(this@WorkoutDayActivity).apply {
                                val w = if (it.weight > 0) " ${it.weight}kg" else ""
                                text = "  ${it.name}$w  ${WorkoutStore.fmtValue(it.value)} ${it.unit}"
                                textSize = 14f
                                setTextColor(0xFF444444.toInt())
                                setPadding(0, 2, 0, 2)
                            })
                        }
                    }
                })
            }
        }

        findViewById<Button>(R.id.btn_add_group).setOnClickListener {
            startActivity(Intent(this, WorkoutLogActivity::class.java).apply {
                putExtra(WorkoutLogActivity.EXTRA_DATE, date)
            })
        }
    }
}
