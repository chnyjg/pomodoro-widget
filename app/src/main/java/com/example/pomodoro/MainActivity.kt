package com.example.pomodoro

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StrikethroughSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val REQ_OVERLAY = 100
    private val REQ_NOTIF = 101
    private lateinit var prefs: SharedPreferences
    private lateinit var preview: AlarmPreview   // 设置页试听（响铃）
    private var previewingRing = false           // 是否正在试听响铃
    private var autoSyncStarted = false          // 本次打开页面是否已触发过自动邮箱备份
    private var syncRunning = false              // 邮箱备份后台任务是否进行中

    private var workMin = 30
    private var breakMin = 5
    private var bgMode = TimerService.BG_MODE_NORMAL
    private var todayCount = 0

    private lateinit var noteList: LinearLayout
    private lateinit var etNote: EditText
    private var armedDeleteId = 0L   // 长按标签后待删除的那一条（显示红叉）
    private var notes = mutableListOf<NoteItem>()
    // 便签配色：标签与输入区统一用高亮浅色低饱和；未选中取同色相稍压暗
    private val noteEditorColors = intArrayOf(
        0xFFFFEBEE.toInt(), 0xFFE8F5E9.toInt(), 0xFFFFF3E0.toInt(),
        0xFFE3F2FD.toInt(), 0xFFF3E5F5.toInt()
    )
    private var editingNoteId = 0L
    private var activeTab = 0
    private lateinit var workout: WorkoutLogController
    private lateinit var calendar: CalendarController

    // 便签段落块：长按裁切成圆角纸片拖动排序、左滑出红色删除键
    private var paraDragging = false
    private var paraArmedDelete = false
    private var paraPending = false
    private var paraDownX = 0f
    private var paraDownY = 0f
    private var paraTouchMoved = false
    private var paraLongPress: Runnable? = null
    private var paraCard: ImageView? = null
    private var paraOverlay: FrameLayout? = null
    private var paraCardTop = 0f
    private var paraCardH = 0
    private var paraDragIndex = -1
    private var paraLockedY = 0f
    private var paraDragText = ""
    private var paraInsertIndex = 0
    private var paraDeleteBtn: TextView? = null
    private var lastMoveY = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(TimerService.PREF, MODE_PRIVATE)
        workMin = prefs.getInt("workMin", 30)
        breakMin = prefs.getInt("breakMin", 5)

        initTabs()
        initNotes()
        workout = buildWorkoutController()
        calendar = CalendarController(this, findViewById(R.id.page_calendar))

        val switchRing = findViewById<Switch>(R.id.switch_ring)
        val switchEdge = findViewById<Switch>(R.id.switch_edge_light)
        switchRing.isChecked = prefs.getBoolean("prefRing", true)
        switchEdge.isChecked = prefs.getBoolean("showEdgeLight", true)
        val switchKnock = findViewById<Switch>(R.id.switch_knock)
        switchKnock.isChecked = prefs.getBoolean("prefKnock", true)
        // 即时生效：开关一拨就写入并通知正在运行的番茄钟，不用等点「保存并启动」
        switchRing.setOnCheckedChangeListener { _, on -> syncSetting("prefRing", on) }
        switchEdge.setOnCheckedChangeListener { _, on -> syncSetting("showEdgeLight", on) }
        switchKnock.setOnCheckedChangeListener { _, on -> syncSetting("prefKnock", on) }

        // 点「响铃提醒」行（开关以外区域）：试听一声，再点一次停止
        preview = AlarmPreview(this)
        findViewById<View>(R.id.row_ring).setOnClickListener { togglePreview() }

        val tvWork = findViewById<TextView>(R.id.tv_work)
        val tvBreak = findViewById<TextView>(R.id.tv_break)
        tvWork.text = workMin.toString()
        tvBreak.text = breakMin.toString()

        // 工作用时：以 5 分钟为单位调整
        findViewById<View>(R.id.btn_work_minus).setOnClickListener {
            if (workMin > 5) { workMin -= 5; tvWork.text = workMin.toString(); syncSetting("workMin", workMin) }
        }
        findViewById<View>(R.id.btn_work_plus).setOnClickListener {
            if (workMin < 180) { workMin += 5; tvWork.text = workMin.toString(); syncSetting("workMin", workMin) }
        }
        findViewById<View>(R.id.btn_break_minus).setOnClickListener {
            if (breakMin > 1) { breakMin--; tvBreak.text = breakMin.toString(); syncSetting("breakMin", breakMin) }   // 下限 1 分钟，避免休息时长为 0
        }
        findViewById<View>(R.id.btn_break_plus).setOnClickListener {
            if (breakMin < 60) { breakMin++; tvBreak.text = breakMin.toString(); syncSetting("breakMin", breakMin) }
        }

        // 响铃次数设置已取消（固定响 1 次）

        // 铃声音量不在设置页单独放：铃声走系统「闹钟音量」，用系统设置里的闹钟音量即可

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
        findViewById<View>(R.id.btn_today_minus).setOnClickListener {
            if (todayCount > 0) { todayCount--; tvToday.text = todayCount.toString(); syncToday() }
        }
        findViewById<View>(R.id.btn_today_plus).setOnClickListener {
            if (todayCount < 99) { todayCount++; tvToday.text = todayCount.toString(); syncToday() }
        }
        // 日历入口已移到顶部「日历」标签页，这一行不再点击跳转

        // 动效设置平时折叠隐藏，点标题行展开/收起（一次设置即可）
        val effectsPanel = findViewById<View>(R.id.effects_panel)
        val tvEffectsArrow = findViewById<TextView>(R.id.tv_effects_arrow)
        findViewById<View>(R.id.row_effects).setOnClickListener {
            val show = effectsPanel.visibility != View.VISIBLE
            effectsPanel.visibility = if (show) View.VISIBLE else View.GONE
            tvEffectsArrow.text = if (show) "▾" else "▸"
        }

        // 邮箱自动备份：保存邮箱/授权码，点按钮立即执行一次（先补回缺失再发送）
        val etEmail = findViewById<EditText>(R.id.et_backup_email)
        val etAuth = findViewById<EditText>(R.id.et_backup_auth)
        // 邮箱设置平时折叠隐藏，点标题行展开/收起（首次配置一次后平时不用看）
        val backupPanel = findViewById<View>(R.id.backup_panel)
        val tvBackupArrow = findViewById<TextView>(R.id.tv_backup_arrow)
        findViewById<View>(R.id.row_backup).setOnClickListener {
            val show = backupPanel.visibility != View.VISIBLE
            backupPanel.visibility = if (show) View.VISIBLE else View.GONE
            tvBackupArrow.text = if (show) "▾" else "▸"
        }
        etEmail.setText(prefs.getString("backupEmail", "yjgdaily@qq.com"))
        etAuth.setText(prefs.getString("backupAuth", ""))
        findViewById<Button>(R.id.btn_backup_now).setOnClickListener {
            saveEmailFields()
            if (EmailBackup.isConfigured(prefs)) runEmailSync(force = true)
        }

        refreshButton()
        showTab(activeTab)
    }

    override fun onResume() {
        super.onResume()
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

    /** 后台执行邮箱同步：先拉取邮箱最新备份补回本地缺失，再发送当天备份（每天一封） */
    private fun runEmailSync(force: Boolean) {
        if (syncRunning) return
        if (!EmailBackup.isConfigured(prefs)) return
        syncRunning = true
        Thread {
            val res = EmailBackup.sync(prefs, force)
            runOnUiThread {
                syncRunning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (res.merged) {
                    reloadSettingsFromPrefs()   // 补回了数据：刷新界面并把内存值对齐，避免保存时用旧值覆盖
                    if (activeTab == 1) workout = buildWorkoutController()
                    if (activeTab == 2) {
                        notes = NoteStore.load(prefs)
                        if (editingNoteId != 0L && notes.none { it.id == editingNoteId }) {
                            editingNoteId = notes.firstOrNull()?.id ?: 0L
                            val cur = notes.firstOrNull { it.id == editingNoteId }
                            etNote.setText(cur?.text ?: "")
                        }
                        renderNotes()
                    }
                }
            }
        }.start()
    }

    /** 邮箱补回数据后刷新设置页显示与内存里的设置值（不清空界面，不重启页面） */
    private fun reloadSettingsFromPrefs() {
        workMin = prefs.getInt("workMin", 30)
        breakMin = prefs.getInt("breakMin", 5)
        findViewById<TextView>(R.id.tv_work).text = workMin.toString()
        findViewById<TextView>(R.id.tv_break).text = breakMin.toString()
        findViewById<Switch>(R.id.switch_ring).isChecked = prefs.getBoolean("prefRing", true)
        findViewById<Switch>(R.id.switch_edge_light).isChecked = prefs.getBoolean("showEdgeLight", true)
        findViewById<Switch>(R.id.switch_knock).isChecked = prefs.getBoolean("prefKnock", true)
        bgMode = (if (prefs.contains("bgMode")) prefs.getInt("bgMode", TimerService.BG_MODE_NORMAL)
                  else if (prefs.getBoolean("transparent", false)) TimerService.BG_MODE_TRANSPARENT
                  else TimerService.BG_MODE_NORMAL)
            .coerceIn(0, TimerService.BG_MODE_NAMES.size - 1)
        findViewById<Button>(R.id.btn_bgmode).text = TimerService.BG_MODE_NAMES[bgMode]
        todayCount = TimerService.todayTomatoes(prefs)
        findViewById<TextView>(R.id.tv_today).text = todayCount.toString()
    }

    /** 试听响铃时拦截音量键，改为调系统「闹钟音量」，按音量键就能直接听到铃声变大变小 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (::preview.isInitialized && preview.isRunning && previewingRing &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            am.adjustStreamVolume(AudioManager.STREAM_ALARM, dir, AudioManager.FLAG_SHOW_UI)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        // 离开设置页立即停掉试听，避免铃声响个不停
        if (::preview.isInitialized) preview.stop()
        previewingRing = false
        saveEmailFields()   // 邮箱/授权码输入即存，下次打开不用重填
        commitNoteEdit()    // 便签输入即存，离开不需要先点保存
    }

    /** 试听响铃：正在响时再点停止；否则响一声（与到点提醒同样的声音与音量通道） */
    private fun togglePreview() {
        if (preview.isRunning && previewingRing) {
            preview.stop()
            previewingRing = false
            return
        }
        previewingRing = true
        preview.startRing()
    }

    private fun hasOverlay() = Settings.canDrawOverlays(this)
    private fun hasNotif() = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun refreshButton() {
        val ok = hasOverlay() && hasNotif()
        val btnSave = findViewById<Button>(R.id.btn_save)
        btnSave.text = if (ok) "启动悬浮窗" else "① 授予必要权限"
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
            putBoolean("showEdgeLight", findViewById<Switch>(R.id.switch_edge_light).isChecked)
            putBoolean("prefKnock", findViewById<Switch>(R.id.switch_knock).isChecked)
            putInt("bgMode", bgMode)
            // 今日番茄数：以手动编辑值覆盖当日计数基准（跨日时同步刷新日期）
            putString("tomatoDate", TimerService.todayStr())
            putInt("tomatoCount", todayCount)
            putInt(TimerService.PREF_TOMATO_DAY + TimerService.todayStr(), todayCount)   // 同步日历当天的数量
        }.apply()

        // 静音/勿扰(DND)穿透引导：若开启了响铃但应用尚未获「修改勿扰设置」授权，
        // 仅首次提示并打开授权页，授权后 alert() 才能在静音/DND 下照常提醒（不阻塞保存）
        val ringOn = findViewById<Switch>(R.id.switch_ring).isChecked
        if (ringOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
            && !getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
            && !prefs.getBoolean("dndGuideShown", false)
        ) {
            prefs.edit().putBoolean("dndGuideShown", true).apply()
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } catch (_: Exception) {}
        }

        launchService()
        finish()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OVERLAY) refreshButton()
        if (requestCode == WorkoutLogController.REQ_EXERCISE) workout.onExerciseConfigResult()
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** 返回键统一回桌面；标签间切换由顶部标签栏负责 */
    private fun goHome() {
        try {
            startActivity(Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
    }

    private fun buildWorkoutController(): WorkoutLogController = WorkoutLogController(
        this, findViewById(R.id.page_workout), prefs, TimerService.todayStr(), embedded = true,
        onBack = { goHome() }
    )

    /** 浏览器式标签：上部两角圆角、下边平直，选中色与内容区背景同色 #f0f0f2 */
    private fun tabBg(selected: Boolean): GradientDrawable {
        val r = dp(8).toFloat()
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            // 未选中取底部按钮同款灰 #d6d7d7（AppCompat button_material_light），与选中 #f0f0f2 拉开明度差
            setColor(Color.parseColor(if (selected) "#f0f0f2" else "#d6d7d7"))
        }
    }

    private fun initTabs() {
        activeTab = prefs.getInt("activeTab", 0).coerceIn(0, 3)
        val tabViews = listOf(
            findViewById<TextView>(R.id.tab_pomodoro),
            findViewById<TextView>(R.id.tab_workout),
            findViewById<TextView>(R.id.tab_notes),
            findViewById<TextView>(R.id.tab_calendar)
        )
        tabViews.forEachIndexed { idx, tv ->
            tv.setOnClickListener { showTab(idx) }
            // 手指在标签栏上滑动：滑到哪个标签就切到哪个标签
            tv.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                        val x = ev.rawX
                        for (i in tabViews.indices) {
                            val loc = IntArray(2)
                            tabViews[i].getLocationOnScreen(loc)
                            if (x >= loc[0] && x < loc[0] + tabViews[i].width) {
                                if (i != activeTab) showTab(i)
                                break
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun showTab(index: Int) {
        // 切走前先把输入框里没点保存的内容写回
        cancelParaDelete()
        commitNoteEdit()
        activeTab = index
        val tabViews = listOf(
            findViewById<TextView>(R.id.tab_pomodoro),
            findViewById<TextView>(R.id.tab_workout),
            findViewById<TextView>(R.id.tab_notes),
            findViewById<TextView>(R.id.tab_calendar)
        )
        val pageViews = listOf(
            findViewById<View>(R.id.page_pomodoro),
            findViewById<View>(R.id.page_workout),
            findViewById<View>(R.id.page_notes),
            findViewById<View>(R.id.page_calendar)
        )
        for (i in tabViews.indices) {
            val sel = i == index
            tabViews[i].background = tabBg(sel)
            tabViews[i].setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
            tabViews[i].setTextColor(if (sel) Color.parseColor("#1a1a1a") else Color.parseColor("#555555"))
            pageViews[i].visibility = if (sel) View.VISIBLE else View.GONE
        }
        prefs.edit().putInt("activeTab", index).apply()
        armedDeleteId = 0L
        if (index == 1 && workout.date != TimerService.todayStr()) workout = buildWorkoutController()
        if (index == 3 && ::calendar.isInitialized) calendar.refresh()
        if (index == 2) {
            val oldEdit = editingNoteId
            notes = NoteStore.load(prefs)
            if (editingNoteId != 0L && notes.none { it.id == editingNoteId }) {
                editingNoteId = 0L
            }
            // 进入便签页默认选中第一条彩色标签，让它与白色输入区连成一体
            if (editingNoteId == 0L && notes.isNotEmpty()) editingNoteId = notes[0].id
            if (editingNoteId != oldEdit) {
                val cur = notes.firstOrNull { it.id == editingNoteId }
                etNote.setText(cur?.text ?: "")
            }
            renderNotes()
        }
    }

    private fun initNotes() {
        noteList = findViewById(R.id.note_list)
        etNote = findViewById(R.id.et_note)
        // 标签列滚动时选中标签位置变化，重画联合阴影
        (noteList.parent as? ScrollView)?.setOnScrollChangeListener { _, _, _, _, _ ->
            findViewById<NotesRowLayout>(R.id.notes_row)?.invalidate()
        }
        notes = NoteStore.load(prefs)
        // 输入即自动保存；任务标记 "@任务" 渲染成复选框，@#任务 表示已完成
        etNote.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (s != null) {
                    applyTodoSpans(s)
                    commitNoteEdit()
                }
            }
        })
        // 点输入区即取消待删除状态
        etNote.setOnClickListener { disarmDelete() }
        findViewById<View>(R.id.page_notes).apply {
            isClickable = true
            setOnClickListener { disarmDelete(); cancelParaDelete() }
        }
        etNote.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (paraPending) {
                        cancelParaPending()
                        return@setOnTouchListener true
                    }
                    paraTouchMoved = false
                    paraDownX = ev.rawX
                    paraDownY = ev.rawY
                    lastMoveY = ev.rawY
                    val lx = ev.x
                    val ly = ev.y
                    paraLongPress?.let { etNote.removeCallbacks(it) }
                    val r = Runnable {
                        if (!paraTouchMoved && !paraDragging) {
                            etNote.cancelLongPress()
                            val off = offsetAtPoint(lx, ly)
                            if (off >= 0) startParaDrag(off)
                        }
                    }
                    paraLongPress = r
                    etNote.postDelayed(r, 360)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (paraDragging) {
                        handleParaDrag(ev)
                        true
                    } else if (paraPending) {
                        true
                    } else {
                        if (!paraTouchMoved) {
                            val dx = ev.rawX - paraDownX
                            val dy = ev.rawY - paraDownY
                            val slop = dp(8).toFloat()
                            if (dx * dx + dy * dy > slop * slop) {
                                paraTouchMoved = true
                                paraLongPress?.let { etNote.removeCallbacks(it) }
                            }
                        }
                        if (paraTouchMoved) {
                            // 只有正文超出输入区高度时才允许滚动，且夹在合法范围内；短文本（几段话）完全不动
                            val layout = etNote.layout
                            val contentH = (layout?.height ?: 0) +
                                etNote.totalPaddingTop + etNote.totalPaddingBottom
                            val maxScroll = (contentH - etNote.height).coerceAtLeast(0)
                            if (maxScroll > 0) {
                                val cur = etNote.scrollY
                                val next = (cur + (lastMoveY - ev.rawY)).toInt()
                                    .coerceIn(0, maxScroll)
                                if (next != cur) etNote.scrollTo(0, next)
                                lastMoveY = ev.rawY
                            }
                        }
                        true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    paraLongPress?.let { etNote.removeCallbacks(it) }
                    if (paraDragging) {
                        finishParaDrag()
                        return@setOnTouchListener true
                    }
                    if (paraPending) {
                        cancelParaPending()
                        return@setOnTouchListener true
                    }
                    if (!paraTouchMoved) {
                        // 轻点：命中复选框则切换完成；否则放置光标并弹出键盘
                        val off = offsetAtPoint(ev.x, ev.y)
                        val text = etNote.text
                        val spans = text.getSpans(
                            maxOf(0, off - 1), minOf(text.length, off + 1), ImageSpan::class.java
                        )
                        val hit = spans.firstOrNull { off in text.getSpanStart(it)..text.getSpanEnd(it) }
                        if (hit != null) {
                            toggleTodo(hit)
                        } else if (off >= 0) {
                            etNote.requestFocus()
                            etNote.setSelection(off.coerceIn(0, text.length))
                            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            imm?.showSoftInput(etNote, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    paraLongPress?.let { etNote.removeCallbacks(it) }
                    if (paraDragging) finishParaDrag()
                    true
                }
                else -> true
            }
        }
        renderNotes()
    }

    /** 把触摸点换算成文本偏移（考虑内边距与滚动） */
    private fun offsetAtPoint(x: Float, y: Float): Int {
        val layout = etNote.layout ?: return -1
        val lx = (x - etNote.totalPaddingLeft + etNote.scrollX)
            .coerceIn(0f, maxOf(0, layout.width - 1).toFloat())
        val ly = (y - etNote.totalPaddingTop + etNote.scrollY)
            .coerceIn(0f, maxOf(0, layout.height - 1).toFloat())
        val line = layout.getLineForVertical(ly.toInt())
        return layout.getOffsetForHorizontal(line, lx)
    }

    /** 段与段之间额外补的空白（段内行距的一半，使段距 = 1.5 倍行距） */
    private fun paraGapPx(): Int {
        val fm = etNote.paint.fontMetrics
        val pitch = (fm.descent - fm.ascent) * etNote.lineSpacingMultiplier + etNote.lineSpacingExtra
        return (pitch * 0.5f).toInt()
    }

    /** 按换行切出非空段落区间（闭区间） */
    private fun paraRanges(s: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        while (start <= s.length) {
            var end = s.indexOf('\n', start)
            if (end < 0) end = s.length
            if (end > start) out.add(start..(end - 1))
            if (end >= s.length) break
            start = end + 1
        }
        return out
    }

    /** 长按段落：把该段从正文中剪出，生成一张圆角矩形「纸片」浮在手指下 */
    private fun startParaDrag(offset: Int) {
        val layout = etNote.layout ?: return
        val s = etNote.text.toString()
        val r = paraRanges(s).firstOrNull { offset in it } ?: return
        val lineStart = layout.getLineForOffset(r.first)
        val lineEnd = layout.getLineForOffset(r.last.coerceAtLeast(r.first))
        // 按字形上下沿裁切，只包含文字本身：不带行距、也不带段与段之间的 1.5 倍空白
        val fmInt = etNote.paint.fontMetricsInt
        val pad = dp(3)
        val top = (layout.getLineBaseline(lineStart) + fmInt.ascent - pad).coerceAtLeast(0)
        val bottom = layout.getLineBaseline(lineEnd) + fmInt.descent + pad
        val h = (bottom - top).coerceAtLeast(1)
        val w = etNote.width
        if (w <= 0) return

        // 把输入区这段区域（含底色与文字）画到圆角矩形里，裁成纸片
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val margin = dp(2).toFloat()
        val rr = dp(12).toFloat()
        val rect = RectF(margin, 0f, w - margin, h.toFloat())
        val clip = Path().apply { addRoundRect(rect, rr, rr, Path.Direction.CW) }
        val topInView = etNote.totalPaddingTop - etNote.scrollY + top
        c.save()
        c.clipPath(clip)
        c.translate(0f, -topInView.toFloat())
        etNote.draw(c)
        c.restore()

        // 原段落索引（删除前）
        val idx = paraRanges(s).indexOfFirst { it.first == r.first }

        // 拖动期间不从正文剪掉该段，只在原位把它隐去（保留占位），避免其余段落重排错位；
        // 松手/删除时再真正改动正文
        hideDraggedPara(r)

        val root = findViewById<ViewGroup>(android.R.id.content)
        val edLoc = IntArray(2)
        etNote.getLocationInWindow(edLoc)
        val rootLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        paraCardTop = topInView.toFloat()
        paraCardH = h
        paraDragIndex = idx
        paraDragText = s.substring(r.first, r.last + 1)
        paraInsertIndex = idx.coerceAtMost(paraRanges(s).size - 1)
        paraDragging = true
        paraArmedDelete = false

        // 与输入区等大的透明浮层：把纸片和删除键都限制在输入区范围内，左滑不会跑到外面
        val overlay = FrameLayout(this).apply {
            clipChildren = true
            clipToPadding = true
            isClickable = false
            isFocusable = false
        }
        val olp = FrameLayout.LayoutParams(etNote.width, etNote.height)
        olp.leftMargin = edLoc[0] - rootLoc[0]
        olp.topMargin = edLoc[1] - rootLoc[1]
        root.addView(overlay, olp)
        paraOverlay = overlay

        val card = ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false
            alpha = 0.98f
        }
        val lp = FrameLayout.LayoutParams(w, h)
        lp.leftMargin = 0
        lp.topMargin = paraCardTop.toInt()
        overlay.addView(card, lp)
        paraCard = card
        card.animate().scaleX(1.03f).scaleY(1.03f).setDuration(110).start()
    }

    private fun handleParaDrag(ev: MotionEvent) {
        val card = paraCard ?: return
        val dx = ev.rawX - paraDownX
        val dy = ev.rawY - paraDownY
        val threshold = dp(56).toFloat()
        if (dx < -threshold) {
            if (!paraArmedDelete) {
                paraArmedDelete = true
                paraLockedY = card.translationY
                showParaDeleteButton()
            }
            // 左滑删除：纸片左端和上下位置都不动，只从右侧逐渐裁掉文字，露出右侧删除键
            card.translationY = paraLockedY
            val visibleW = (card.width + dx).toInt().coerceIn(dp(24), card.width)
            card.clipBounds = Rect(0, 0, visibleW, card.height)
            positionParaDeleteButton()
        } else {
            if (paraArmedDelete) {
                paraArmedDelete = false
                hideParaDeleteButton()
                card.clipBounds = null
            }
            card.translationY = dy
            paraInsertIndex = insertionIndexAtCard()
        }
    }

    /** 拖动期间把原段落文字隐去（与输入区底色同色），占位不动，避免其余段落重排 */
    private fun hideDraggedPara(r: IntRange) {
        val ed = etNote.text
        val end = (r.last + 1).coerceAtMost(ed.length)
        if (r.first >= end) return
        ed.getSpans(r.first, end, ImageSpan::class.java).forEach { ed.removeSpan(it) }
        ed.getSpans(r.first, end, ForegroundColorSpan::class.java).forEach { ed.removeSpan(it) }
        ed.getSpans(r.first, end, StrikethroughSpan::class.java).forEach { ed.removeSpan(it) }
        val ni = notes.indexOfFirst { it.id == editingNoteId }
        val bg = if (ni >= 0) noteEditorColors[ni % noteEditorColors.size] else Color.WHITE
        ed.setSpan(ForegroundColorSpan(bg), r.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** 取消拖动时恢复被隐去的段落显示 */
    private fun restoreHiddenPara() {
        applyTodoSpans(etNote.text)
    }

    /** 把拖动段落从正文中删掉（连同相邻换行） */
    private fun deleteDraggedPara() {
        val ed = etNote.text
        val s = ed.toString()
        val r = paraRanges(s).getOrNull(paraDragIndex) ?: return
        var delStart = r.first
        var delEnd = (r.last + 1).coerceAtMost(ed.length)
        if (delEnd < ed.length && ed[delEnd] == '\n') {
            delEnd++
        } else if (delStart > 0 && ed[delStart - 1] == '\n') {
            delStart--
        }
        if (delStart < delEnd) ed.delete(delStart, delEnd)
    }

    /** 松手落位：把拖动段落移到剩余段落的第 index 个位置 */
    private fun dropDraggedPara(index: Int) {
        deleteDraggedPara()
        insertDraggedPara(index)
        removeParaCard()
    }

    /** 纸片中心当前位于剩余段落列表的插入位置 */
    private fun insertionIndexAtCard(): Int {
        val layout = etNote.layout ?: return paraInsertIndex
        val cardCenterInView = paraCardTop + (paraCard?.translationY ?: 0f) + paraCardH / 2f
        val yText = cardCenterInView - etNote.totalPaddingTop + etNote.scrollY
        val ranges = paraRanges(etNote.text.toString())
        val remaining = ranges.filterIndexed { i, _ -> i != paraDragIndex }
        for ((i, r) in remaining.withIndex()) {
            val ls = layout.getLineForOffset(r.first)
            val le = layout.getLineForOffset(r.last)
            val mid = (layout.getLineTop(ls) + layout.getLineBottom(le)) / 2f
            if (yText < mid) return i
        }
        return remaining.size
    }

    /** 纸片应落入的 Y 偏移（相对初始位置），用于松手回位动画 */
    private fun paraSlotTranslationY(index: Int): Float {
        val layout = etNote.layout ?: return 0f
        val s = etNote.text.toString()
        val remaining = paraRanges(s).filterIndexed { i, _ -> i != paraDragIndex }
        val topOffset = etNote.totalPaddingTop - etNote.scrollY
        val targetTop: Int = if (remaining.isEmpty()) {
            etNote.totalPaddingTop
        } else if (index >= remaining.size) {
            val last = remaining.last()
            val le = layout.getLineForOffset(last.last)
            topOffset + layout.getLineBottom(le) - paraCardH
        } else {
            val r = remaining[index.coerceAtLeast(0)]
            val ls = layout.getLineForOffset(r.first)
            topOffset + layout.getLineTop(ls)
        }
        return targetTop - paraCardTop
    }

    private fun showParaDeleteButton() {
        val overlay = paraOverlay ?: return
        var btn = paraDeleteBtn
        if (btn == null) {
            btn = TextView(this).apply {
                text = "删除"
                textSize = 14f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(0xFFE53935.toInt())
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener { confirmDeleteParaCard() }
            }
            overlay.addView(btn, FrameLayout.LayoutParams(dp(60), dp(40)))
            paraDeleteBtn = btn
        }
        if (btn.parent !== overlay) {
            (btn.parent as? ViewGroup)?.removeView(btn)
            overlay.addView(btn, FrameLayout.LayoutParams(dp(60), dp(40)))
        }
        btn.visibility = View.VISIBLE
        positionParaDeleteButton()
    }

    private fun positionParaDeleteButton() {
        val btn = paraDeleteBtn ?: return
        val card = paraCard ?: return
        val overlay = paraOverlay ?: return
        val bw = dp(60)
        val bh = dp(40)
        // 固定在输入区右边缘内侧，垂直跟随纸片
        val x = (overlay.width - bw - dp(6)).coerceAtLeast(0)
        val y = (paraCardTop + card.translationY + (card.height - bh) / 2f)
            .toInt()
            .coerceIn(0, (overlay.height - bh).coerceAtLeast(0))
        val lp = btn.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = x
        lp.topMargin = y
        btn.layoutParams = lp
    }

    private fun hideParaDeleteButton() {
        paraDeleteBtn?.visibility = View.GONE
    }

    private fun finishParaDrag() {
        val card = paraCard ?: return
        if (paraArmedDelete) {
            // 保持纸片停在左侧、红色删除键待点；点别处则取消并归位
            paraDragging = false
            paraPending = true
            positionParaDeleteButton()
            return
        }
        paraDragging = false
        val targetY = paraSlotTranslationY(paraInsertIndex)
        card.animate().translationY(targetY).setDuration(160).withEndAction {
            dropDraggedPara(paraInsertIndex)
        }.start()
    }

    /** 把纸片文字插回正文第 index 段位置 */
    private fun insertDraggedPara(index: Int) {
        if (paraDragText.isEmpty()) return
        val ed = etNote.text
        val s = ed.toString()
        val ranges = paraRanges(s)
        val at: Int
        val ins: String
        when {
            s.isEmpty() -> {
                at = 0
                ins = paraDragText
            }
            index <= 0 -> {
                at = 0
                ins = paraDragText + "\n"
            }
            index >= ranges.size -> {
                at = s.length
                ins = "\n" + paraDragText
            }
            else -> {
                at = ranges[index].first
                ins = paraDragText + "\n"
            }
        }
        ed.insert(at, ins)
        commitNoteEdit()
    }

    private fun removeParaCard() {
        val card = paraCard ?: return
        (card.parent as? ViewGroup)?.removeView(card)
        paraCard = null
        hideParaDeleteButton()
        paraDeleteBtn?.let { b -> (b.parent as? ViewGroup)?.removeView(b) }
        paraDeleteBtn = null
        paraOverlay?.let { o -> (o.parent as? ViewGroup)?.removeView(o) }
        paraOverlay = null
        paraArmedDelete = false
        paraPending = false
        paraDragIndex = -1
        paraLockedY = 0f
        paraDragText = ""
    }

    /** 点红色删除键：纸片淡出丢弃，再把该段从正文删掉 */
    private fun confirmDeleteParaCard() {
        val card = paraCard ?: return
        hideParaDeleteButton()
        paraPending = false
        paraDragging = false
        card.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(140).withEndAction {
            deleteDraggedPara()
            removeParaCard()
            commitNoteEdit()
        }.start()
    }

    /** 待删除时点别处：取消删除，纸片滑回原位，恢复段落显示 */
    private fun cancelParaPending() {
        if (!paraPending) return
        val card = paraCard ?: return
        paraPending = false
        hideParaDeleteButton()
        card.clipBounds = null
        card.translationX = 0f
        card.animate().translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(150).withEndAction {
                restoreHiddenPara()
                removeParaCard()
            }.start()
    }

    private fun cancelParaDelete() {
        if (paraPending) cancelParaPending()
    }

    /** 把文本里所有任务标记重画成复选框/@#完成态（灰度+删除线） */
    private fun applyTodoSpans(editable: Editable) {
        editable.getSpans(0, editable.length, ImageSpan::class.java).forEach { editable.removeSpan(it) }
        editable.getSpans(0, editable.length, ForegroundColorSpan::class.java).forEach { editable.removeSpan(it) }
        editable.getSpans(0, editable.length, StrikethroughSpan::class.java).forEach { editable.removeSpan(it) }
        editable.getSpans(0, editable.length, ParaGapSpan::class.java).forEach { editable.removeSpan(it) }
        val s = editable.toString()
        // 段间距：段与段之间的距离取段内行距的 1.5 倍（即在段尾换行行下方多补半个行距）
        val paraGap = paraGapPx()
        if (paraGap > 0) {
            for (i in s.indices) {
                if (s[i] == '\n') {
                    editable.setSpan(ParaGapSpan(paraGap), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        var from = 0
        while (from < s.length) {
            val at = s.indexOf('@', from)
            if (at < 0) break
            var lineEnd = s.indexOf('\n', at)
            if (lineEnd < 0) lineEnd = s.length
            val nextAt = s.indexOf('@', at + 1)
            val end = if (nextAt in 0 until lineEnd) nextAt else lineEnd
            val done = at + 1 < end && s[at + 1] == '#'
            val markerEnd = if (done) at + 2 else at + 1
            val boxDrawable = TodoBoxDrawable(dp(20), done, dp(4))
            val box = CenteredImageSpan(boxDrawable)
            editable.setSpan(box, at, markerEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (done && markerEnd < end) {
                editable.setSpan(
                    ForegroundColorSpan(Color.parseColor("#9E9E9E")),
                    markerEnd, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                editable.setSpan(
                    StrikethroughSpan(), markerEnd, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            from = end
        }
    }

    /** 点击复选框：未完成 → @# 完成；完成 → @ 未完成；已完成整行滑到底部并按完成先后归位 */
    private fun toggleTodo(span: ImageSpan) {
        val text = etNote.text
        val s = text.getSpanStart(span)
        val e = text.getSpanEnd(span)
        if (s < 0 || e <= s) return
        val wasDone = (e - s) >= 2
        val replacement = if (wasDone) "@" else "@#"
        val str = text.toString()
        var lineEnd = str.indexOf('\n', e)
        if (lineEnd < 0) lineEnd = str.length
        val nextAt = str.indexOf('@', e)
        val taskEnd = if (nextAt in 0 until lineEnd) nextAt else lineEnd
        val task = str.substring(e, taskEnd).trim()
        text.replace(s, e, replacement)
        // 记录完成先后：越早完成在列表越前，越晚完成越靠后
        val order = loadDoneOrder()
        order.remove(task)
        if (!wasDone && task.isNotEmpty()) order.add(task)
        saveDoneOrder(order)
        applyTodoSpans(text)
        commitNoteEdit()
        reorderTodoLines()
        // 光标放回刚操作的这条任务行末
        val newStr = etNote.text.toString()
        var pos = 0
        for (line in newStr.split("\n")) {
            val body = line.trimStart().removePrefix("@#").removePrefix("@").trim()
            if (task.isNotEmpty() && body == task) {
                etNote.setSelection((pos + line.length).coerceIn(0, newStr.length))
                break
            }
            pos += line.length + 1
        }
    }

    /** 已完成顺序表（按完成先后排列的任务文字），存 SharedPreferences */
    private fun loadDoneOrder(): MutableList<String> {
        val out = mutableListOf<String>()
        try {
            val arr = org.json.JSONArray(prefs.getString("noteTodoDoneOrder", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val t = arr.optString(i)
                if (t.isNotEmpty()) out.add(t)
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun saveDoneOrder(list: List<String>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString("noteTodoDoneOrder", arr.toString()).apply()
    }

    /**
     * 已完成的任务整行滑到文本最底部；已完成区里越晚完成的越靠上、越早完成的越靠下；
     * 未完成行与普通文本保持原顺序留在上部。
     */
    private fun reorderTodoLines() {
        val raw = etNote.text.toString()
        if (raw.isEmpty()) return
        val trailingNl = raw.endsWith("\n")
        val body = if (trailingNl) raw.dropLast(1) else raw
        val lines = body.split("\n")
        val order = loadDoneOrder()
        val top = mutableListOf<String>()
        val done = mutableListOf<Pair<String, Int>>()
        for (line in lines) {
            val t = line.trimStart()
            if (t.startsWith("@#")) {
                val task = t.substring(2).trim()
                // 无完成记录（手动敲 @# 或旧数据）记 -1，视为最早完成排最下
                done.add(line to order.indexOf(task))
            } else {
                top.add(line)
            }
        }
        if (done.isEmpty()) return
        // 稳定降序：越晚完成 rank 越大越靠上；同 rank 保持原相对顺序
        val sortedDone = done.sortedByDescending { it.second }.map { it.first }
        val newText = (top + sortedDone).joinToString("\n") + if (trailingNl) "\n" else ""
        if (newText != raw) etNote.setText(newText)
    }

    /** 颜色压暗一级，用于未选中标签 */
    private fun dimColor(color: Int, factor: Float = 0.86f): Int {
        val r = ((color shr 16 and 0xFF) * factor).toInt().coerceIn(0, 255)
        val g = ((color shr 8 and 0xFF) * factor).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * factor).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** 所有标签同一形状：左侧半圆圆头、右侧正方形贴着输入区；描边默认用同色线勾 */
    private fun noteItemBg(color: Int, borderColor: Int = color) = NoteTagDrawable(
        color,
        borderColor = borderColor,
        strokeWidth = dp(1).toFloat()
    )

    /** 输入区背景：左两角直角（贴标签）、右两角 8dp 圆角 */
    private fun noteEditorBg(color: Int) = GradientDrawable().apply {
        setColor(color)
        val r = 8f * resources.displayMetrics.density
        cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
    }

    private fun renderNotes() {
        noteList.removeAllViews()
        val itemH = dp(40)
        val gap = dp(8)
        etNote.background = noteEditorBg(Color.WHITE)
        var selectedTag: View? = null
        var selectedColor = Color.WHITE
        for ((idx, n) in notes.withIndex()) {
            val sel = n.id == editingNoteId
            val armed = n.id == armedDeleteId
            val base = noteEditorColors[idx % noteEditorColors.size]
            if (sel) {
                // 输入区与选中标签同用一块高亮浅色低饱和底，两者当一块整的来投外阴影
                etNote.background = noteEditorBg(base)
                selectedColor = base
            }
            val tv = TextView(this).apply {
                if (armed) {
                    // 长按后变红底白叉，点它即删除该标签及文字
                    text = "×"
                    textSize = 20f
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setTextColor(Color.WHITE)
                    background = noteItemBg(0xFFE53935.toInt())
                } else {
                    // 选中与输入区同色高亮浅色；未选中同色相稍压暗
                    background = noteItemBg(if (sel) base else dimColor(base, 0.94f))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (armed) confirmDeleteNote(n.id) else selectNote(n)
                }
                setOnLongClickListener {
                    if (armedDeleteId != n.id) {
                        armedDeleteId = n.id
                        renderNotes()
                    }
                    true
                }
            }
            if (sel && !armed) selectedTag = tv
            noteList.addView(tv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, itemH
            ).apply {
                // 标签之间紧贴，不脱开、不留缝
                bottomMargin = 0
                marginEnd = 0
            })
        }
        val addGray = Color.parseColor("#555555")
        val add = TextView(this).apply {
            text = "＋"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = noteItemBg(Color.WHITE, Color.WHITE)
            setTextColor(addGray)
            isClickable = true
            isFocusable = true
            setOnClickListener { startNewNote() }
        }
        noteList.addView(add, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, itemH
        ).apply {
            bottomMargin = gap
            marginEnd = 0
        })
        // 选中标签与输入区联合成一块投外阴影，接缝之间不再各投各的
        findViewById<NotesRowLayout>(R.id.notes_row)
            .setShadowTargets(selectedTag, if (selectedTag != null) etNote else null, selectedColor)
    }

    private fun disarmDelete() {
        if (armedDeleteId != 0L) {
            armedDeleteId = 0L
            renderNotes()
        }
    }

    private fun nextNoteId(): Long {
        var id = System.currentTimeMillis()
        while (notes.any { it.id == id }) id++
        return id
    }

    /** 把输入框当前内容写回当前便签并落盘；切标签、离页、暂停时调用，避免没点保存就丢 */
    private fun commitNoteEdit() {
        if (!::etNote.isInitialized) return
        val id = editingNoteId
        if (id == 0L) return
        val idx = notes.indexOfFirst { it.id == id }
        if (idx < 0) return
        val text = etNote.text.toString().trim()
        if (notes[idx].text == text) return
        notes[idx] = notes[idx].copy(text = text)
        NoteStore.save(prefs, notes)
    }

    private fun selectNote(n: NoteItem) {
        if (n.id == editingNoteId) return
        cancelParaDelete()
        commitNoteEdit()
        armedDeleteId = 0L
        val cur = notes.firstOrNull { it.id == n.id } ?: n
        editingNoteId = cur.id
        etNote.setText(cur.text)
        etNote.setSelection(cur.text.length)
        renderNotes()
    }

    /** 点「＋」在现有标签下方追加一条新彩色标签并选中，立即落盘 */
    private fun startNewNote() {
        cancelParaDelete()
        commitNoteEdit()
        armedDeleteId = 0L
        val id = nextNoteId()
        notes.add(NoteItem(id, "", System.currentTimeMillis()))
        NoteStore.save(prefs, notes)
        editingNoteId = id
        etNote.setText("")
        renderNotes()
        etNote.requestFocus()
    }

    /** 长按标签后点叉：删除该标签及其中文字；删的是当前条则切到相邻一条 */
    private fun confirmDeleteNote(id: Long) {
        val idx = notes.indexOfFirst { it.id == id }
        if (idx >= 0) {
            notes.removeAt(idx)
            NoteStore.save(prefs, notes)
            if (editingNoteId == id) {
                val next = notes.getOrNull(minOf(idx, notes.lastIndex))
                editingNoteId = next?.id ?: 0L
                etNote.setText(next?.text ?: "")
                if (next != null) etNote.setSelection(next.text.length)
            }
        }
        armedDeleteId = 0L
        renderNotes()
    }
}
