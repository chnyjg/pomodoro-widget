package com.example.pomodoro

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置与运动记录的备份/恢复（导出成一个 JSON 文件，重装 App 后可导入还原）。
 *
 * 导出内容：SharedPreferences 里的全部键值（设置项、动作定义、运动日志、每日番茄/日历计数等），
 * 每个值带类型标记，避免 JSON 解析后 Int/Long/Boolean 混淆。
 * 文件可存到手机「下载」目录、网盘，或发到微信/邮箱给自己保存。
 */
object BackupHelper {

    private const val APP_TAG = "pomodoro-widget"
    private const val BACKUP_VERSION = 1

    /** 导出为 JSON 字符串 */
    fun export(prefs: SharedPreferences): String {
        val prefsObj = JSONObject()
        for ((key, value) in prefs.all) {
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

    /** 备份摘要（导出时间 + 记录数量），用于恢复前确认；不是有效备份返回 null */
    fun describe(json: String): String? {
        return try {
            val root = JSONObject(json)
            if (root.optString("app") != APP_TAG) return null
            val prefsObj = root.optJSONObject("prefs") ?: return null
            val logStr = prefsObj.optJSONObject("workout_log")?.optString("v") ?: "[]"
            val groups = try { JSONArray(logStr).length() } catch (_: Exception) { 0 }
            val exStr = prefsObj.optJSONObject("exercise_defs")?.optString("v") ?: "[]"
            val exercises = try { JSONArray(exStr).length() } catch (_: Exception) { 0 }
            "备份时间：${root.optString("exportedAt")}\n运动记录：$groups 组 · 动作：$exercises 个"
        } catch (_: Exception) {
            null
        }
    }

    /** 用备份整体覆盖当前设置与记录；成功返回恢复的条目数，失败返回 -1 */
    fun restore(prefs: SharedPreferences, json: String): Int {
        return try {
            val root = JSONObject(json)
            if (root.optString("app") != APP_TAG) return -1
            val prefsObj = root.optJSONObject("prefs") ?: return -1
            val e = prefs.edit().clear()
            var count = 0
            val keys = prefsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val o = prefsObj.optJSONObject(key) ?: continue
                when (o.optString("t")) {
                    "b" -> e.putBoolean(key, o.optBoolean("v"))
                    "i" -> e.putInt(key, o.optInt("v"))
                    "l" -> e.putLong(key, o.optLong("v"))
                    "f" -> e.putFloat(key, o.optDouble("v").toFloat())
                    "s" -> e.putString(key, o.optString("v"))
                    "set" -> {
                        val arr = o.optJSONArray("v") ?: JSONArray()
                        val set = HashSet<String>()
                        for (i in 0 until arr.length()) set.add(arr.optString(i))
                        e.putStringSet(key, set)
                    }
                    else -> continue
                }
                count++
            }
            e.apply()
            count
        } catch (_: Exception) {
            -1
        }
    }

    /** 建议的备份文件名：番茄钟备份_20261229_1655.json */
    fun suggestedFileName(): String =
        "番茄钟备份_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".json"
}
