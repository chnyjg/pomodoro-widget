package com.example.pomodoro

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * 设置页试听：按当前响铃次数设置真实响一遍铃声或震一遍，让用户判断次数/时长是否合适。
 *
 * 参数与 TimerService.alert() 保持一致：
 * - 响铃：每遍播一记完整“叮”（系统默认闹钟音频截出的第一声），遍间间隔 800ms，共 ringTimes 遍
 * - 震动：每遍震 300ms，遍间间隔 800ms，共 ringTimes 遍
 * 试听与真实提醒互相独立（不依赖服务是否在运行），stop() 可随时中止。
 */
class AlarmPreview(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var running = false
    private var played = 0
    private var times = 2
    private var vibrateOnly = false

    private val nextRunnable = Runnable { playOne() }

    val isRunning: Boolean get() = running

    /** 按 ringTimes 试响铃声（不震动） */
    fun startRing(times: Int) = start(times, vibrateOnly = false)

    /** 按 ringTimes 试震（不响铃） */
    fun startVibrate(times: Int) = start(times, vibrateOnly = true)

    private fun start(times: Int, vibrateOnly: Boolean) {
        stop()
        this.times = times.coerceIn(1, 5)
        this.vibrateOnly = vibrateOnly
        played = 0
        running = true
        playOne()
    }

    fun stop() {
        running = false
        handler.removeCallbacks(nextRunnable)
        releasePlayer()
        try { (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel() } catch (_: Exception) { }
    }

    private fun playOne() {
        if (!running) return
        if (vibrateOnly) {
            // 只震动：震 300ms 算一遍；注意不能震完立刻 cancel，否则马达刚启动就被取消，完全感觉不到
            vibrateAlarm(longArrayOf(0, VIBRATE_MS))
            played++
            if (played < times) {
                handler.postDelayed(nextRunnable, VIBRATE_MS + RING_GAP_MS)
            } else {
                endNaturally()   // 最后一遍让震动自己走完，不 cancel
            }
            return
        }
        try {
            releasePlayer()
            var uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val beepPath = if (uri != null) RingtoneBeepExtractor.getFirstBeepWav(context, uri) else null
            val mp = MediaPlayer()
            if (beepPath != null) mp.setDataSource(beepPath) else mp.setDataSource(context, uri)
            val ab = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            // FLAG_BYPASS_INTERRUPTION_POLICY=4 是 AOSP 隐藏常量（公开 SDK 未暴露，只能用字面值）
            if (canBypassDnd()) ab.setFlags(4)
            mp.setAudioAttributes(ab.build())
            mp.isLooping = false
            var counted = false
            mp.setOnCompletionListener {
                if (!counted) {
                    counted = true
                    releasePlayer()
                    onOneFinished()
                }
            }
            mp.setOnErrorListener { p, _, _ ->
                if (!counted) {
                    counted = true
                    try { p.release() } catch (_: Exception) { }
                    if (player === p) player = null
                    onOneFinished()
                }
                true
            }
            mp.prepare()
            player = mp
            mp.start()
        } catch (_: Exception) {
            releasePlayer()
            onOneFinished()
        }
    }

    private fun onOneFinished() {
        if (!running) return
        played++
        if (played < times) handler.postDelayed(nextRunnable, RING_GAP_MS)
        else endNaturally()
    }

    /** 正常播完/震完：只清理状态，不调用 vibrator.cancel()，避免把最后一遍震动掐断 */
    private fun endNaturally() {
        running = false
        handler.removeCallbacks(nextRunnable)
        releasePlayer()
    }

    private fun canBypassDnd(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .isNotificationPolicyAccessGranted

    private fun releasePlayer() {
        try { player?.release() } catch (_: Exception) { }
        player = null
    }

    /** 震动：默认走普通震动（任何模式都能震）；仅勿扰模式且已获授权时才用闹钟声轨尝试穿透 */
    private fun vibrateAlarm(pattern: LongArray) {
        try {
            val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = VibrationEffect.createWaveform(pattern, -1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && inDndWithAccess()) {
                    v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
                } else {
                    v.vibrate(effect)
                }
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, -1)
            }
        } catch (_: Exception) { }
    }

    /** 是否处于勿扰模式且已获「修改勿扰设置」授权 */
    private fun inDndWithAccess(): Boolean {
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.isNotificationPolicyAccessGranted &&
                nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val RING_GAP_MS = 800L   // 与 TimerService 的遍间间隔一致
        private const val VIBRATE_MS = 300L    // 每遍震动时长
    }
}
