package com.example.pomodoro

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份数据层：把 SharedPreferences 里的设置与记录导出成一个 JSON 字符串（发邮件用），
 * 以及把邮箱里的备份与本地比对，把本地缺失的记录补回来。
 *
 * 导出内容：设置项、动作定义、运动日志、每日番茄/日历计数等；每个值带类型标记（b/i/l/f/s/set）。
 * 不导出：邮箱地址/授权码/备份时间等以 backup 开头的键，以及计时器运行态（running/phase 等）。
 */
object BackupHelper {

    private const val APP_TAG = "pomodoro-widget"
    private const val BACKUP_VERSION = 1

    /** 计时器运行态等临时键：不进备份，也不参与补回 */
    private val TRANSIENT_KEYS = setOf("running", "paused", "phase", "remaining", "lastTick")

    private fun skipKey(key: String): Boolean =
        key.startsWith("backup", ignoreCase = true) || key in TRANSIENT_KEYS

    /** 导出为 JSON 字符串 */
    fun export(prefs: SharedPreferences): String {
        val prefsObj = JSONObject()
        for ((key, value) in prefs.all) {
            if (skipKey(key)) continue
            val o = JSONObject()
            when (value) {
                is Boolean -> o.put("t", "b").put("v", value)
                is Int -> o.put("t", "i").put("v", value)
                is Long -> o.put("t", "l").put("v", value)
                is Float -> o.put("t", "f").put("v", value.toDouble())
                is String -> o.put("t", "s").put("v", value)
                is Set<*> -> {
                    val arr = JSONArray()
                    for (s in value) arr.put(s.toString())
                    o.put("t", "set").put("v", arr)
                }
                else -> continue
            }
            prefsObj.put(key, o)
        }
        return JSONObject()
            .put("app", APP_TAG)
            .put("version", BACKUP_VERSION)
            .put("exportedAt", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            .put("prefs", prefsObj)
            .toString(2)
    }

    data class MergeResult(val changed: Boolean, val summary: String)

    /**
     * 把邮箱备份与本地比对，补回本地缺失的部分（不覆盖本地已有且更新的数据）：
     * - 运动日志 workout_log：按组 id 合并，本地没有的组补进来
 * - 动作定义 exercise_defs：按动作名合并，本地没有的动作补进来
 * - 便签 notes_items：按 id 合并，本地没有的便签补进来
 * - 番茄日历 tomato_day_* / tomatoCount：本地没有或备份值更大时取备份值（番茄数只增不减）
     * - 其他设置项：仅本地完全没有该键时补上
     */
    fun mergeMissing(prefs: SharedPreferences, json: String): MergeResult {
        val root = try { JSONObject(json) } catch (_: Exception) { return MergeResult(false, "") }
        if (root.optString("app") != APP_TAG) return MergeResult(false, "")
        val prefsObj = root.optJSONObject("prefs") ?: return MergeResult(false, "")

        val e = prefs.edit()
        var groupsAdded = 0
        var exercisesAdded = 0
        var notesAdded = 0
        var keysFilled = 0

        val keys = prefsObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (skipKey(key)) continue
            val o = prefsObj.optJSONObject(key) ?: continue
            when (key) {
                "workout_log" -> {
                    val backupLog = try { JSONArray(o.optString("v", "[]")) } catch (_: Exception) { continue }
                    val localLog = try { JSONArray(prefs.getString(key, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
                    val ids = HashSet<Long>()
                    for (i in 0 until localLog.length()) {
                        localLog.optJSONObject(i)?.let { ids.add(it.optLong("id", 0L)) }
                    }
                    for (i in 0 until backupLog.length()) {
                        val g = backupLog.optJSONObject(i) ?: continue
                        val id = g.optLong("id", 0L)
                        if (id != 0L && ids.add(id)) {
                            localLog.put(g)
                            groupsAdded++
                        }
                    }
                    if (groupsAdded > 0) e.putString(key, localLog.toString())
                }
                "exercise_defs" -> {
                    val backupDefs = try { JSONArray(o.optString("v", "[]")) } catch (_: Exception) { continue }
                    val localDefs = try { JSONArray(prefs.getString(key, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
                    val names = HashSet<String>()
                    for (i in 0 until localDefs.length()) {
                        localDefs.optJSONObject(i)?.let { names.add(it.optString("name", "")) }
                    }
                    for (i in 0 until backupDefs.length()) {
                        val d = backupDefs.optJSONObject(i) ?: continue
                        val n = d.optString("name", "").trim()
                        if (n.isNotEmpty() && names.add(n)) {
                            localDefs.put(d)
                            exercisesAdded++
                        }
                    }
                    if (exercisesAdded > 0) e.putString(key, localDefs.toString())
                }
                "notes_items" -> {
                    val backupNotes = try { JSONArray(o.optString("v", "[]")) } catch (_: Exception) { continue }
                    val localNotes = try { JSONArray(prefs.getString(key, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
                    val ids = HashSet<Long>()
                    for (i in 0 until localNotes.length()) {
                        localNotes.optJSONObject(i)?.let { ids.add(it.optLong("id", 0L)) }
                    }
                    for (i in 0 until backupNotes.length()) {
                        val n = backupNotes.optJSONObject(i) ?: continue
                        val id = n.optLong("id", 0L)
                        if (id != 0L && ids.add(id)) {
                            localNotes.put(n)
                            notesAdded++
                        }
                    }
                    if (notesAdded > 0) e.putString(key, localNotes.toString())
                }
                else -> {
                    if (key.startsWith(TimerService.PREF_TOMATO_DAY) || key == "tomatoCount") {
                        val bv = o.optInt("v", 0)
                        if (!prefs.contains(key)) {
                            e.putInt(key, bv)
                            keysFilled++
                        } else if (bv > prefs.getInt(key, 0)) {
                            e.putInt(key, bv)
                            keysFilled++
                        }
                    } else if (key == "tomatoDate") {
                        // 保留本地当前日期，不动
                    } else if (!prefs.contains(key)) {
                        if (!putByType(e, key, o)) continue
                        keysFilled++
                    }
                }
            }
        }
        e.apply()

        val parts = ArrayList<String>()
        if (groupsAdded > 0) parts.add("补回 $groupsAdded 条运动记录")
        if (exercisesAdded > 0) parts.add("补回 $exercisesAdded 个动作")
        if (notesAdded > 0) parts.add("补回 $notesAdded 条便签")
        if (keysFilled > 0) parts.add("补回 $keysFilled 项设置/番茄数")
        return MergeResult(parts.isNotEmpty(), parts.joinToString("、"))
    }

    private fun putByType(e: SharedPreferences.Editor, key: String, o: JSONObject): Boolean {
        return when (o.optString("t")) {
            "b" -> { e.putBoolean(key, o.optBoolean("v")); true }
            "i" -> { e.putInt(key, o.optInt("v")); true }
            "l" -> { e.putLong(key, o.optLong("v")); true }
            "f" -> { e.putFloat(key, o.optDouble("v").toFloat()); true }
            "s" -> { e.putString(key, o.optString("v")); true }
            "set" -> {
                val arr = o.optJSONArray("v") ?: JSONArray()
                val set = HashSet<String>()
                for (i in 0 until arr.length()) set.add(arr.optString(i))
                e.putStringSet(key, set)
                true
            }
            else -> false
        }
    }
}
