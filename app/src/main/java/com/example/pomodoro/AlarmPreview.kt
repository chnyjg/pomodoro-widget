package com.example.pomodoro

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build

/**
 * 设置页试听：按真实到点提醒的同一套参数响一遍铃声，让用户判断声音是否合适。
 *
 * 与 TimerService 的响铃参数保持一致：
 * - 播一记完整“叮”（系统默认闹钟音频截出的第一声），走闹钟音轨（USAGE_ALARM）
 * - 响铃次数固定 1 次（设置页已取消次数设置）
 * 试听与真实提醒互相独立（不依赖服务是否在运行），stop() 可随时中止。
 */
class AlarmPreview(private val context: Context) {

    private var player: MediaPlayer? = null
    private var running = false

    val isRunning: Boolean get() = running

    /** 试响一声（完整一记“叮”） */
    fun startRing() {
        stop()
        running = true
        playOne()
    }

    fun stop() {
        running = false
        releasePlayer()
    }

    private fun playOne() {
        if (!running) return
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
                    endNaturally()
                }
            }
            mp.setOnErrorListener { p, _, _ ->
                if (!counted) {
                    counted = true
                    try { p.release() } catch (_: Exception) { }
                    if (player === p) player = null
                    endNaturally()
                }
                true
            }
            mp.prepare()
            player = mp
            mp.start()
        } catch (_: Exception) {
            releasePlayer()
            endNaturally()
        }
    }

    /** 正常播完：只清理状态 */
    private fun endNaturally() {
        running = false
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
}
