package com.example.pomodoro

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val REQ_OVERLAY = 100
    private val REQ_NOTIF = 101
    private lateinit var prefs: SharedPreferences
    private lateinit var preview: AlarmPreview   // 设置页试听（响铃/震动）
    private var previewKind = ""                 // 当前试听类型："ring" / "vibrate" / ""
    private var autoSyncStarted = false          // 本次打开页面是否已触发过自动邮箱备份
    private var syncRunning = false              // 邮箱备份后台任务是否进行中

    private var workMin = 30
    private var breakMin = 5
    private var ringTimes = 2
    private var bgMode = TimerService.BG_MODE_NORMAL
    private var todayCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(TimerService.PREF, MODE_PRIVATE)
        workMin = prefs.getInt("workMin", 30)
        breakMin = prefs.getInt("breakMin", 5)
        ringTimes = prefs.getInt("ringTimes", 2).coerceIn(1, 5)

        val switchRing = findViewById<Switch>(R.id.switch_ring)
        val switchVib = findViewById<Switch>(R.id.switch_vibrate)
        val switchEdge = findViewById<Switch>(R.id.switch_edge_light)
        switchRing.isChecked = prefs.getBoolean("prefRing", true)
        switchVib.isChecked = prefs.getBoolean("prefVibrate", true)
        switchEdge.isChecked = prefs.getBoolean("showEdgeLight", true)
        val switchKnock = findViewById<Switch>(R.id.switch_knock)
        switchKnock.isChecked = prefs.getBoolean("prefKnock", true)
        // 即时生效：开关一拨就写入并通知正在运行的番茄钟，不用等点「保存并启动」
        switchRing.setOnCheckedChangeListener { _, on -> syncSetting("prefRing", on) }
        switchVib.setOnCheckedChangeListener { _, on -> syncSetting("prefVibrate", on) }
        switchEdge.setOnCheckedChangeListener { _, on -> syncSetting("showEdgeLight", on) }
        switchKnock.setOnCheckedChangeListener { _, on -> syncSetting("prefKnock", on) }

        // 点「响铃提醒」「震动提醒」行（开关以外区域）：按当前响铃次数试听一遍，再点一次停止
        preview = AlarmPreview(this)
        findViewById<View>(R.id.row_ring).setOnClickListener { togglePreview("ring") }
        findViewById<View>(R.id.row_vibrate).setOnClickListener { togglePreview("vibrate") }

        val tvWork = findViewById<TextView>(R.id.tv_work)
        val tvBreak = findViewById<TextView>(R.id.tv_break)
        tvWork.text = workMin.toString()
        tvBreak.text = breakMin.toString()

        // 工作用时：以 5 分钟为单位调整
        findViewById<Button>(R.id.btn_work_minus).setOnClickListener {
            if (workMin > 5) { workMin -= 5; tvWork.text = workMin.toString(); syncSetting("workMin", workMin) }
        }
        findViewById<Button>(R.id.btn_work_plus).setOnClickListener {
            if (workMin < 180) { workMin += 5; tvWork.text = workMin.toString(); syncSetting("workMin", workMin) }
        }
        findViewById<Button>(R.id.btn_break_minus).setOnClickListener {
            if (breakMin > 1) { breakMin--; tvBreak.text = breakMin.toString(); syncSetting("breakMin", breakMin) }   // 下限 1 分钟，避免休息时长为 0
        }
        findViewById<Button>(R.id.btn_break_plus).setOnClickListener {
            if (breakMin < 60) { breakMin++; tvBreak.text = breakMin.toString(); syncSetting("breakMin", breakMin) }
        }

        // 响铃次数：1~5 次
        val tvRingTimes = findViewById<TextView>(R.id.tv_ring_times)
        tvRingTimes.text = ringTimes.toString()
        findViewById<Button>(R.id.btn_ring_minus).setOnClickListener {
            if (ringTimes > 1) { ringTimes--; tvRingTimes.text = ringTimes.toString(); syncSetting("ringTimes", ringTimes) }
        }
        findViewById<Button>(R.id.btn_ring_plus).setOnClickListener {
            if (ringTimes < 5) { ringTimes++; tvRingTimes.text = ringTimes.toString(); syncSetting("ringTimes", ringTimes) }
        }

        // 铃声音量：铃声走系统「闹钟音量」声轨，平时按音量键调的是媒体音量所以没反应；
        // 这里直接调闹钟音量，铃声大小立即生效（系统级设置，会保留）
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val tvRingVol = findViewById<TextView>(R.id.tv_ring_vol)
        findViewById<Button>(R.id.btn_ring_vol_minus).setOnClickListener {
            am.adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            showRingVolume(am, tvRingVol)
        }
        findViewById<Button>(R.id.btn_ring_vol_plus).setOnClickListener {
            am.adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            showRingVolume(am, tvRingVol)
        }

        // 悬浮窗背景模式：点击循环切换 普通 → 透明 → 玻璃
        // 兼容旧版本的 transparent 布尔 key
        bgMode = if (prefs.contains("bgMode")) prefs.getInt("bgMode", TimerService.BG_MODE_NORMAL)
                 else if (prefs.getBoolean("transparent", false)) TimerService.BG_MODE_TRANSPARENT
                 else TimerService.BG_MODE_NORMAL
        bgMode = bgMode.coerceIn(0, TimerService.BG_MODE_NAMES.size - 1)  // 防脏值越界
        val btnBgMode = findViewById<Button>(R.id.btn_bgmode)
        btnBgMode.text = TimerService.BG_MODE_NAMES[bgMode]
        btnBgMode.setOnClickListener {
            bgMode = (bgMode + 1) % TimerService.BG_MODE_NAMES.size
            btnBgMode.text = TimerService.BG_MODE_NAMES[bgMode]
            syncSetting("bgMode", bgMode)   // 背景模式即时同步到悬浮窗
        }

        val tvToday = findViewById<TextView>(R.id.tv_today)
        todayCount = TimerService.todayTomatoes(prefs)
        tvToday.text = todayCount.toString()
        // 手动调整今日番茄数：即时写入（含日历当天数量）并同步悬浮窗/通知
        val syncToday = {
            val t = TimerService.todayStr()
            prefs.edit()
                .putString("tomatoDate", t)
                .putInt("tomatoCount", todayCount)
                .putInt(TimerService.PREF_TOMATO_DAY + t, todayCount)
                .apply()
            notifyServiceApply()
        }
        findViewById<Button>(R.id.btn_today_minus).setOnClickListener {
            if (todayCount > 0) { todayCount--; tvToday.text = todayCount.toString(); syncToday() }
        }
        findViewById<Button>(R.id.btn_today_plus).setOnClickListener {
            if (todayCount < 99) { todayCount++; tvToday.text = todayCount.toString(); syncToday() }
        }
        // 点“今日已完成”整行进入日历查看历史
        findViewById<View>(R.id.row_today).setOnClickListener {
            startActivity(Intent(this, CalendarActivity::class.java))
        }

        // 运动记录入口
        findViewById<Button>(R.id.btn_record_workout).setOnClickListener {
            startActivity(Intent(this, WorkoutLogActivity::class.java))
        }
        findViewById<View>(R.id.row_exercises).setOnClickListener {
            startActivity(Intent(this, ExerciseConfigActivity::class.java))
        }

        // 邮箱自动备份：保存邮箱/授权码，点按钮立即执行一次（先补回缺失再发送）
        val etEmail = findViewById<EditText>(R.id.et_backup_email)
        val etAuth = findViewById<EditText>(R.id.et_backup_auth)
        val tvAuthHint = findViewById<TextView>(R.id.tv_backup_auth_hint)
        etEmail.setText(prefs.getString("backupEmail", "yjgdaily@qq.com"))
        etAuth.setText(prefs.getString("backupAuth", ""))
        // 实时显示识别到的授权码位数，方便确认有没有粘多/粘漏（不显示明文）
        val updateAuthHint = {
            val n = EmailBackup.cleanAuth(etAuth.text.toString()).length
            tvAuthHint.text = when {
                n == 0 -> "授权码：只保留字母数字，QQ 邮箱应为 16 位"
                n == 16 -> "已识别授权码 16 位 ✓"
                else -> "已识别授权码 $n 位（QQ 邮箱应为 16 位，当前可能多粘/少粘了内容）"
            }
        }
        etAuth.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = updateAuthHint()
        })
        updateAuthHint()
        findViewById<Button>(R.id.btn_backup_now).setOnClickListener {
            saveEmailFields()
            if (!EmailBackup.isConfigured(prefs)) {
                Toast.makeText(this, "请先填写邮箱地址和授权码", Toast.LENGTH_SHORT).show()
            } else {
                runEmailSync(force = true)
            }
        }

        refreshButton()
    }

    override fun onResume() {
        super.onResume()
        findViewById<TextView>(R.id.tv_exercise_count).text =
            "${WorkoutStore.loadExercises(prefs).size} 个动作"
        showRingVolume(getSystemService(Context.AUDIO_SERVICE) as AudioManager,
            findViewById(R.id.tv_ring_vol))
        refreshBackupStatus()
        // 每天首次打开 App：自动从邮箱补回缺失记录，并发送当天最新备份
        if (!autoSyncStarted && EmailBackup.isConfigured(prefs)) {
            autoSyncStarted = true
            runEmailSync(force = false)
        }
    }

    /** 把邮箱输入框内容写入 prefs（仅在有变化时写，避免无谓触发） */
    private fun saveEmailFields() {
        // 只保留合法字符：粘贴授权码时常带上中文说明/空格/换行，清洗后再存
        val email = EmailBackup.cleanEmail(findViewById<EditText>(R.id.et_backup_email).text.toString().trim())
        val auth = EmailBackup.cleanAuth(findViewById<EditText>(R.id.et_backup_auth).text.toString())
        val oldEmail = prefs.getString("backupEmail", "") ?: ""
        val oldAuth = prefs.getString("backupAuth", "") ?: ""
        if (email != oldEmail || auth != oldAuth) {
            prefs.edit().putString("backupEmail", email).putString("backupAuth", auth).apply()
        }
    }

    private fun refreshBackupStatus() {
        val tv = findViewById<TextView>(R.id.tv_backup_status)
        val d = prefs.getString("backupLastDate", "") ?: ""
        val t = prefs.getString("backupLastTime", "") ?: ""
        tv.text = if (d.isNotEmpty())
            "上次备份：$d $t\n每天首次打开 App 自动发送最新备份到邮箱，并从邮箱补回手机里缺失的记录"
        else
            "每天首次打开 App 自动发送最新备份到邮箱，并从邮箱补回手机里缺失的记录"
    }

    /** 后台执行邮箱同步：先拉取邮箱最新备份补回本地缺失，再发送当天备份（每天一封） */
    private fun runEmailSync(force: Boolean) {
        if (syncRunning) {
            Toast.makeText(this, "邮箱同步进行中…", Toast.LENGTH_SHORT).show()
            return
        }
        if (!EmailBackup.isConfigured(prefs)) return
        syncRunning = true
        val tv = findViewById<TextView>(R.id.tv_backup_status)
        tv.text = "正在同步邮箱备份…"
        Thread {
            val res = EmailBackup.sync(prefs, force)
            runOnUiThread {
                syncRunning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (res.merged) reloadSettingsFromPrefs()   // 补回了数据：刷新界面并把内存值对齐，避免保存时用旧值覆盖
                refreshBackupStatus()
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** 邮箱补回数据后刷新设置页显示与内存里的设置值（不清空界面，不重启页面） */
    private fun reloadSettingsFromPrefs() {
        workMin = prefs.getInt("workMin", 30)
        breakMin = prefs.getInt("breakMin", 5)
        ringTimes = prefs.getInt("ringTimes", 2).coerceIn(1, 5)
        findViewById<TextView>(R.id.tv_work).text = workMin.toString()
        findViewById<TextView>(R.id.tv_break).text = breakMin.toString()
        findViewById<TextView>(R.id.tv_ring_times).text = ringTimes.toString()
        findViewById<Switch>(R.id.switch_ring).isChecked = prefs.getBoolean("prefRing", true)
        findViewById<Switch>(R.id.switch_vibrate).isChecked = prefs.getBoolean("prefVibrate", true)
        findViewById<Switch>(R.id.switch_edge_light).isChecked = prefs.getBoolean("showEdgeLight", true)
        findViewById<Switch>(R.id.switch_knock).isChecked = prefs.getBoolean("prefKnock", true)
        bgMode = (if (prefs.contains("bgMode")) prefs.getInt("bgMode", TimerService.BG_MODE_NORMAL)
                  else if (prefs.getBoolean("transparent", false)) TimerService.BG_MODE_TRANSPARENT
                  else TimerService.BG_MODE_NORMAL)
            .coerceIn(0, TimerService.BG_MODE_NAMES.size - 1)
        findViewById<Button>(R.id.btn_bgmode).text = TimerService.BG_MODE_NAMES[bgMode]
        todayCount = TimerService.todayTomatoes(prefs)
        findViewById<TextView>(R.id.tv_today).text = todayCount.toString()
        findViewById<TextView>(R.id.tv_exercise_count).text =
            "${WorkoutStore.loadExercises(prefs).size} 个动作"
    }

    /** 刷新「铃声音量」百分比显示（系统闹钟音量） */
    private fun showRingVolume(am: AudioManager, tv: TextView) {
        val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        tv.text = if (max > 0) "${cur * 100 / max}%" else "0%"
    }

    /** 试听响铃时拦截音量键，改为调「闹钟音量」，按音量键就能直接听到铃声变大变小 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (::preview.isInitialized && preview.isRunning && previewKind == "ring" &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            am.adjustStreamVolume(AudioManager.STREAM_ALARM, dir, AudioManager.FLAG_SHOW_UI)
            val tv = findViewById<TextView>(R.id.tv_ring_vol)
            showRingVolume(am, tv)
            Toast.makeText(this, "铃声音量（闹钟音量）：${tv.text}", Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        // 离开设置页立即停掉试听，避免铃声响个不停
        if (::preview.isInitialized) preview.stop()
        previewKind = ""
        saveEmailFields()   // 邮箱/授权码输入即存，下次打开不用重填
    }

    /** 试听：正在试听同类时再点停止；否则按当前 ringTimes 试响/试震一遍 */
    private fun togglePreview(kind: String) {
        if (preview.isRunning && previewKind == kind) {
            preview.stop()
            previewKind = ""
            Toast.makeText(this, "已停止试听", Toast.LENGTH_SHORT).show()
            return
        }
        previewKind = kind
        if (kind == "ring") {
            preview.startRing(ringTimes)
            Toast.makeText(this, "试听：响铃 $ringTimes 次（按音量键调铃声大小，再点一次停止）", Toast.LENGTH_SHORT).show()
        } else {
            preview.startVibrate(ringTimes)
            Toast.makeText(this, "试听：震动 $ringTimes 次（再点一次停止）", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hasOverlay() = Settings.canDrawOverlays(this)
    private fun hasNotif() = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun refreshButton() {
        val ok = hasOverlay() && hasNotif()
        val tvPerm = findViewById<TextView>(R.id.tv_perm)
        val btnSave = findViewById<Button>(R.id.btn_save)
        tvPerm.visibility = if (ok) View.GONE else View.VISIBLE
        btnSave.text = if (ok) "保存并启动悬浮窗" else "① 授予必要权限"
        btnSave.setOnClickListener {
            if (ok) saveAndLaunch() else requestPerms()
        }
    }

    private fun requestPerms() {
        when {
            !hasOverlay() -> startActivityForResult(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                REQ_OVERLAY
            )
            !hasNotif() -> ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF
            )
        }
    }

    private fun saveAndLaunch() {
        prefs.edit().apply {
            putInt("workMin", workMin)
            putInt("breakMin", breakMin)
            putBoolean("prefRing", findViewById<Switch>(R.id.switch_ring).isChecked)
            putBoolean("prefVibrate", findViewById<Switch>(R.id.switch_vibrate).isChecked)
            putInt("ringTimes", ringTimes)
            putBoolean("showEdgeLight", findViewById<Switch>(R.id.switch_edge_light).isChecked)
            putBoolean("prefKnock", findViewById<Switch>(R.id.switch_knock).isChecked)
            putInt("bgMode", bgMode)
            // 今日番茄数：以手动编辑值覆盖当日计数基准（跨日时同步刷新日期）
            putString("tomatoDate", TimerService.todayStr())
            putInt("tomatoCount", todayCount)
            putInt(TimerService.PREF_TOMATO_DAY + TimerService.todayStr(), todayCount)   // 同步日历当天的数量
        }.apply()

        // 静音/勿扰(DND)穿透引导：若开启了响铃/震动但应用尚未获「修改勿扰设置」授权，
        // 仅首次提示并打开授权页，授权后 alert() 才能在静音/DND 下照常提醒（不阻塞保存）
        val ringOn = findViewById<Switch>(R.id.switch_ring).isChecked
        val vibOn = findViewById<Switch>(R.id.switch_vibrate).isChecked
        if ((ringOn || vibOn) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
            && !getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
            && !prefs.getBoolean("dndGuideShown", false)
        ) {
            prefs.edit().putBoolean("dndGuideShown", true).apply()
            Toast.makeText(this, "如需静音/勿扰时也提醒，请在设置中授权本应用「修改勿扰设置」", Toast.LENGTH_LONG).show()
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } catch (_: Exception) {}
        }

        launchService()
        finish()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OVERLAY) refreshButton()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) refreshButton()
    }

    private fun launchService() {
        try {
            val i = Intent(this, TimerService::class.java).apply { action = TimerService.ACTION_CONFIGURE }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i)
            else startService(i)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** 单项设置改动：立即写盘并通知运行中的番茄钟服务重读应用（不启动、不重置计时） */
    private fun syncSetting(key: String, value: Any) {
        val e = prefs.edit()
        when (value) {
            is Boolean -> e.putBoolean(key, value)
            is Int -> e.putInt(key, value)
            is String -> e.putString(key, value)
        }
        e.apply()
        notifyServiceApply()
    }

    /** 服务在跑时通知它即时重读配置；没跑就不发，避免把未启动的服务拉起来 */
    private fun notifyServiceApply() {
        if (!TimerService.isAlive) return
        try {
            startService(Intent(this, TimerService::class.java).apply {
                action = TimerService.ACTION_APPLY_SETTINGS
            })
        } catch (_: Exception) { }
    }
}
