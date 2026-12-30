package com.example.pomodoro

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 一张便签纸：text 为这张纸上的内容，color 为配色下标（0..4） */
data class NoteItem(val id: Long, val text: String, val ts: Long, val color: Int = 0)

/** 便签数据：存在同一个 SharedPreferences 的 notes_items 键里，随邮箱备份一起导出/补回 */
object NoteStore {
    const val KEY = "notes_items"
    const val COLOR_COUNT = 5

    fun load(prefs: SharedPreferences): MutableList<NoteItem> {
        val arr = try { JSONArray(prefs.getString(KEY, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val list = ArrayList<NoteItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text", "")
            val id = o.optLong("id", 0L)
            if (id == 0L) continue
            // 旧数据没有 color 字段：按顺序轮流分配，保证相邻纸张颜色不同
            val color = if (o.has("color")) o.optInt("color", 0) else (i % COLOR_COUNT)
            // 点「＋」新建但还没写内容的空白标签也保留
            list.add(NoteItem(id, text, o.optLong("ts", id), color))
        }
        // 按创建顺序：先写的在上，新增的排在下方
        list.sortWith(compareBy<NoteItem> { it.ts }.thenBy { it.id })
        return list
    }

    fun save(prefs: SharedPreferences, list: List<NoteItem>) {
        val arr = JSONArray()
        for (n in list) {
            arr.put(JSONObject().put("id", n.id).put("text", n.text).put("ts", n.ts).put("color", n.color))
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    /** 竖向小标签只取内容头两三个字 */
    fun shortTitle(text: String, limit: Int = 3): String =
        text.replace('\r', ' ').replace('\n', ' ').trim().take(limit)

    /** 标题取内容头一两句话，最多 22 字，超出截断 */
    fun title(text: String): String {
        val clean = text.replace('\r', ' ').replace('\n', ' ').replace(Regex("[ \\t]+"), " ").trim()
        if (clean.isEmpty()) return ""
        val limit = 22
        var sentences = 0
        var cut = -1
        for (i in clean.indices) {
            when (clean[i]) {
                '。', '！', '？', '!', '?', '；', ';' -> {
                    sentences++
                    if (sentences == 2) { cut = i + 1; break }
                }
            }
        }
        val raw = if (cut in 1..limit) clean.substring(0, cut).trim()
                  else clean.substring(0, minOf(limit, clean.length)).trim()
        return if (clean.length > raw.length) "$raw…" else raw
    }
}
