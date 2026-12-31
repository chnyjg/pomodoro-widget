package com.example.pomodoro

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 运动记录数据层（全部存本地 SharedPreferences，不引数据库）。
 *
 * 数据模型：
 * - 动作定义 exercise_defs：[{"name":"引体向上","unit":"个"}, ...]，单位取 个/秒/分钟
 * - 运动日志 workout_log：[{"id":123,"date":"2026-12-29","time":"14:30",
 *     "items":[{"name":"引体向上","unit":"个","value":12}, ...]}, ...]
 *   一条日志 = 一次休息（5 分钟）里做的「一组」动作。item 里冗余存 unit 快照，
 *   这样以后改了动作单位，历史记录仍能按当时的单位正确显示。
 */
object WorkoutStore {

    val UNITS = arrayOf("个", "秒", "分钟", "层")
    val WEIGHT_UNITS = arrayOf("千克", "磅")
    const val WEIGHT_KG = "千克"
    const val WEIGHT_LB = "磅"

    /** weight 为负重数值，weightUnit 为其单位（千克/磅），0 表示自重/不设负重 */
    data class Exercise(val name: String, val unit: String, val weight: Int = 0, val weightUnit: String = WEIGHT_KG)
    data class WorkoutItem(val name: String, val unit: String, val value: Float, val weight: Int = 0, val weightUnit: String = WEIGHT_KG)
    data class WorkoutGroup(val id: Long, val date: String, val time: String, val items: List<WorkoutItem>)

    private const val KEY_EXERCISES = "exercise_defs"
    private const val KEY_LOG = "workout_log"
    private const val WALL_SQUAT = "靠墙静蹲"
    private const val OLD_WALL_SQUAT = "靠墙深蹲"
    private const val PLANK = "平板支撑"

    /** 用户提到的常见动作，首次进入时预置；用户删空后不重复恢复 */
    private val DEFAULT_EXERCISES = listOf(
        Exercise("引体向上", "个"),
        Exercise("俯卧撑", "个"),
        Exercise("靠墙静蹲", "秒"),
        Exercise("健腹轮", "个"),
        Exercise("深蹲", "个")
    )

    // ---------- 动作定义 ----------

    fun loadExercises(prefs: SharedPreferences): List<Exercise> {
        if (!prefs.contains(KEY_EXERCISES)) {
            saveExercises(prefs, DEFAULT_EXERCISES)
            return DEFAULT_EXERCISES
        }
        val raw = try {
            val arr = JSONArray(prefs.getString(KEY_EXERCISES, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name", "").trim()
                val unit = o.optString("unit", "个")
                val weight = o.optInt("weight", 0).coerceAtLeast(0)
                val wu = o.optString("weightUnit", WEIGHT_KG)
                if (name.isEmpty()) null else Exercise(
                    name, if (unit in UNITS) unit else "个", weight,
                    if (wu in WEIGHT_UNITS) wu else WEIGHT_KG
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        // 同名动作只保留最后一条定义，位置仍在首次出现处（防御旧数据里的重名项）
        val list = LinkedHashMap<String, Exercise>().apply {
            for (e in raw) this[e.name] = e
        }.values.toList()
        // 旧名迁移：靠墙深蹲 -> 靠墙静蹲（动作定义与历史记录一并改，只触发一次）
        if (list.any { it.name == OLD_WALL_SQUAT }) {
            val migrated = list
                .map { if (it.name == OLD_WALL_SQUAT) Exercise(WALL_SQUAT, it.unit, it.weight, it.weightUnit) else it }
                .distinctBy { it.name }
            saveExercises(prefs, migrated)
            renameInLog(prefs, OLD_WALL_SQUAT, WALL_SQUAT)
            return migrated
        }
        // 平板支撑按时间计（秒，5 秒一档）：若此前误建成"个/层"，一次性改成"秒"；
        // 已是时间单位则不动，改完幂等；历史日志的 unit 快照保持不变。
        if (list.any { it.name == PLANK && it.unit != "秒" && it.unit != "分钟" }) {
            val migrated = list.map {
                if (it.name == PLANK && it.unit != "秒" && it.unit != "分钟")
                    Exercise(it.name, "秒", it.weight, it.weightUnit) else it
            }
            saveExercises(prefs, migrated)
            return migrated
        }
        return list
    }

    /** 把动作移到指定位置（记录页点选时固定排位：追加到已固定动作之后，不再互相挤动） */
    fun pinExerciseAt(prefs: SharedPreferences, name: String, index: Int) {
        val list = loadExercises(prefs).toMutableList()
        val cur = list.indexOfFirst { it.name == name }
        if (cur < 0 || cur == index) return
        val e = list.removeAt(cur)
        list.add(index.coerceIn(0, list.size), e)
        saveExercises(prefs, list)
    }

    /**
     * 负重单位是动作属性，历史日志里的单位应与当前动作定义一致；数值快照不动。
     * 只改 weightUnit 字段，改过一次后幂等（无差异不写盘）。
     */
    private fun alignWeightUnitsInLog(prefs: SharedPreferences, exercises: List<Exercise>) {
        val units = exercises.associate { it.name to it.weightUnit }
        if (units.isEmpty()) return
        try {
            val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
            var changed = false
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val itemsArr = o.optJSONArray("items") ?: continue
                for (j in 0 until itemsArr.length()) {
                    val it = itemsArr.optJSONObject(j) ?: continue
                    val want = units[it.optString("name", "").trim()] ?: continue
                    if (it.optString("weightUnit", WEIGHT_KG) != want) {
                        it.put("weightUnit", want)
                        changed = true
                    }
                }
            }
            if (changed) prefs.edit().putString(KEY_LOG, arr.toString()).apply()
        } catch (_: Exception) { }
    }

    /** 历史日志条目里的动作名批量改名 */
    private fun renameInLog(prefs: SharedPreferences, from: String, to: String) {
        try {
            val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
            var changed = false
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val itemsArr = o.optJSONArray("items") ?: continue
                for (j in 0 until itemsArr.length()) {
                    val it = itemsArr.optJSONObject(j) ?: continue
                    if (it.optString("name", "") == from) {
                        it.put("name", to)
                        changed = true
                    }
                }
            }
            if (changed) prefs.edit().putString(KEY_LOG, arr.toString()).apply()
        } catch (_: Exception) { }
    }

    fun saveExercises(prefs: SharedPreferences, list: List<Exercise>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(JSONObject()
                .put("name", e.name)
                .put("unit", e.unit)
                .put("weight", e.weight)
                .put("weightUnit", e.weightUnit))
        }
        prefs.edit().putString(KEY_EXERCISES, arr.toString()).apply()
    }

    // ---------- 运动日志 ----------

    fun loadGroups(prefs: SharedPreferences): List<WorkoutGroup> {
        alignWeightUnitsInLog(prefs, loadExercises(prefs))
        return try {
            val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull groupLoop@{ i ->
                val o = arr.optJSONObject(i) ?: return@groupLoop null
                val itemsArr = o.optJSONArray("items") ?: JSONArray()
                val items = (0 until itemsArr.length()).mapNotNull itemLoop@{ j ->
                    val it = itemsArr.optJSONObject(j) ?: return@itemLoop null
                    val name = it.optString("name", "").trim()
                    val value = it.optDouble("value", 0.0).toFloat()
                    val wu = it.optString("weightUnit", WEIGHT_KG)
                    if (name.isEmpty() || value <= 0f) null
                    else WorkoutItem(
                        name, it.optString("unit", "个"), value,
                        it.optInt("weight", 0).coerceAtLeast(0),
                        if (wu in WEIGHT_UNITS) wu else WEIGHT_KG
                    )
                }
                // 空组也保留：允许 0 保存，计数与明细都要能看到
                WorkoutGroup(
                    id = o.optLong("id", 0L),
                    date = o.optString("date", ""),
                    time = o.optString("time", ""),
                    items = items
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addGroup(prefs: SharedPreferences, date: String, time: String, items: List<WorkoutItem>) {
        val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
        val obj = JSONObject()
            .put("id", System.currentTimeMillis())
            .put("date", date)
            .put("time", time)
        val itemsArr = JSONArray()
        for (it in items) {
            itemsArr.put(JSONObject()
                .put("name", it.name)
                .put("unit", it.unit)
                .put("weight", it.weight)
                .put("weightUnit", it.weightUnit)
                .put("value", it.value.toDouble()))
        }
        obj.put("items", itemsArr)
        arr.put(obj)
        prefs.edit().putString(KEY_LOG, arr.toString()).apply()
    }

    /** 修改某一组里某个动作的数值（明细页点某一组直接用键盘改） */
    fun updateItemValue(prefs: SharedPreferences, groupId: Long, name: String, newValue: Float): Boolean {
        try {
            val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optLong("id", 0L) != groupId) continue
                val itemsArr = o.optJSONArray("items") ?: return false
                for (j in 0 until itemsArr.length()) {
                    val it = itemsArr.optJSONObject(j) ?: continue
                    if (it.optString("name", "").trim() == name) {
                        it.put("value", newValue.toDouble())
                        prefs.edit().putString(KEY_LOG, arr.toString()).apply()
                        return true
                    }
                }
                return false
            }
        } catch (_: Exception) { }
        return false
    }

    /** 删除某一组里某个动作的记录；该组删空后整组一并删除 */
    fun removeItemFromGroup(prefs: SharedPreferences, groupId: Long, name: String): Boolean {
        try {
            val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
            val keptGroups = JSONArray()
            var changed = false
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optLong("id", 0L) != groupId) { keptGroups.put(o); continue }
                val itemsArr = o.optJSONArray("items") ?: JSONArray()
                val keptItems = JSONArray()
                var removed = false
                for (j in 0 until itemsArr.length()) {
                    val it = itemsArr.optJSONObject(j) ?: continue
                    if (it.optString("name", "").trim() == name) { removed = true; continue }
                    keptItems.put(it)
                }
                if (!removed) { keptGroups.put(o); continue }
                changed = true
                if (keptItems.length() > 0) {
                    o.put("items", keptItems)
                    keptGroups.put(o)
                }
                // items 删空：整组丢弃，不计入组数
            }
            if (changed) prefs.edit().putString(KEY_LOG, keptGroups.toString()).apply()
            return changed
        } catch (_: Exception) { }
        return false
    }

    fun deleteGroup(prefs: SharedPreferences, id: Long) {
        val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("id", 0L) != id) kept.put(o)
        }
        prefs.edit().putString(KEY_LOG, kept.toString()).apply()
    }

    fun groupsOn(prefs: SharedPreferences, date: String): List<WorkoutGroup> =
        loadGroups(prefs).filter { it.date == date }.sortedBy { it.time }

    /** 各动作最近一次记录的那条（按日期+时间倒序取第一条），供记录页预填上次做的量 */
    fun lastItems(prefs: SharedPreferences): Map<String, WorkoutItem> {
        val res = HashMap<String, WorkoutItem>()
        val groups = loadGroups(prefs)
            .sortedWith(compareByDescending<WorkoutGroup> { it.date }.thenByDescending { it.time })
        for (g in groups) {
            for (it in g.items) {
                if (!res.containsKey(it.name)) res[it.name] = it
            }
        }
        return res
    }

    /** 指定日期各动作的已记录合计（动作名 -> 合计），供记录页显示当天累计 */
    fun dayTotals(prefs: SharedPreferences, date: String): Map<String, Float> {
        val acc = HashMap<String, Float>()
        for (g in groupsOn(prefs, date)) {
            for (it in g.items) {
                acc[it.name] = (acc[it.name] ?: 0f) + it.value
            }
        }
        return acc
    }

    /** 指定日期所在周（周一~周日）的日期区间 */
    fun weekRange(date: String): Pair<String, String> {
        val c = Calendar.getInstance()
        try {
            val parts = date.split("-").map { it.toInt() }
            c.set(parts[0], parts[1] - 1, parts[2])
        } catch (_: Exception) {
            // 用今天
        }
        // 周一=0 ... 周日=6
        val dow = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val monday = Calendar.getInstance().apply {
            set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
            add(Calendar.DAY_OF_MONTH, -dow)
        }
        val sunday = Calendar.getInstance().apply {
            set(monday.get(Calendar.YEAR), monday.get(Calendar.MONTH), monday.get(Calendar.DAY_OF_MONTH))
            add(Calendar.DAY_OF_MONTH, 6)
        }
        return formatDate(monday) to formatDate(sunday)
    }

    fun formatDate(c: Calendar): String = String.format(
        Locale.US, "%04d-%02d-%02d",
        c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
    )

    fun nowTime(): String = SimpleDateFormat("HH:mm", Locale.US).format(Calendar.getInstance().time)

    /** 数值显示：整数不带小数点，小数最多保留两位并去掉末尾 0（分钟换算更准） */
    fun fmtValue(v: Float): String {
        val r = Math.round(v * 100f) / 100f
        return if (r == r.toLong().toFloat()) r.toLong().toString()
        else String.format(Locale.US, "%.2f", r).trimEnd('0').trimEnd('.')
    }

    /** 计量单位简写：个不显示，分用一个撇、秒用两个撇，其余（层）照常 */
    fun displayUnit(unit: String): String = when (unit) {
        "个" -> ""
        "分钟" -> "'"
        "秒" -> "''"
        else -> unit
    }

    /** 数值 + 单位，"个"不带单位；如 "20"、'1''、'1'''、"3 层" */
    fun fmtAmount(v: Float, unit: String): String {
        val u = displayUnit(unit)
        return fmtValue(v) + if (u.isEmpty()) "" else " $u"
    }

    /** 负重 + 单位：半角括号括起，数字与单位用不换行空格绑定避免拆行；0 返回空，如 "(9磅)" */
    fun fmtWeight(weight: Int, weightUnit: String): String =
        if (weight > 0) "($weight\u00A0$weightUnit)" else ""

    /**
     * 动作名 + 第二行负重：名称加深加粗，负重小一号，形成字号/字重层次。
     * tail 追加在第一行末尾（如 " · 今日明细"），同样用名称样式。
     */
    fun styledLabel(
        ctx: Context,
        name: String,
        weight: String,
        tail: String = "",
        nameColor: Int = 0xFF1A1A1A.toInt(),
        subColor: Int = 0xFF777777.toInt(),
        nameSp: Float = 15f,
        subSp: Float = 12f
    ): CharSequence {
        val d = ctx.resources.displayMetrics.density
        val first = name + tail
        val sb = SpannableStringBuilder(first)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, first.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(AbsoluteSizeSpan((nameSp * d).toInt()), 0, first.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(nameColor), 0, first.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (weight.isNotEmpty()) {
            val start = sb.length
            sb.append("\n").append(weight)
            val from = start + 1
            sb.setSpan(StyleSpan(Typeface.NORMAL), from, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(AbsoluteSizeSpan((subSp * d).toInt()), from, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(subColor), from, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    data class SummaryItem(val name: String, val value: Float, val unit: String, val weight: Int, val weightUnit: String = WEIGHT_KG)

    data class WeekSummary(
        val groupCount: Int,
        /** 每个动作各自合计，按动作定义顺序排列 */
        val totals: List<SummaryItem>
    )

    /** 一周汇总：总组数 + 每个动作各自合计（单位混用不能相加，故按动作分别统计） */
    fun weekSummary(prefs: SharedPreferences, date: String): WeekSummary {
        val (start, end) = weekRange(date)
        val groups = loadGroups(prefs).filter { it.date in start..end }
        val acc = LinkedHashMap<String, SummaryItem>()
        for (g in groups) {
            for (it in g.items) {
                val prev = acc[it.name]
                val useCurrent = it.weight > 0
                acc[it.name] = SummaryItem(
                    name = it.name,
                    value = (prev?.value ?: 0f) + it.value,
                    unit = it.unit,
                    weight = if (useCurrent) it.weight else prev?.weight ?: 0,
                    weightUnit = if (useCurrent) it.weightUnit else prev?.weightUnit ?: it.weightUnit
                )
            }
        }
        // 按当前动作定义顺序输出，再补上历史里已删掉的动作
        val order = loadExercises(prefs).map { it.name }
        val sortedNames = order.filter { it in acc } + (acc.keys - order)
        val totals = sortedNames.map { acc[it]!! }
        return WeekSummary(groups.size, totals)
    }
}
