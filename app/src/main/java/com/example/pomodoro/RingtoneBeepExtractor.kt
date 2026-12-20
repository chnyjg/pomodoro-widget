package com.example.pomodoro

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 从系统默认闹钟音频里截出「第一声完整的叮」。
 *
 * 背景：系统闹钟音频往往在一整个文件里录了好几声叮（小米默认音就是 6 声），
 * 直接播完整文件会导致「响 1 次」听起来是 6 声。这里把音频解码成 PCM，
 * 用短时能量（RMS）找到第一段声音的起止，单独存成 WAV 供播放器使用。
 *
 * 提取结果缓存在内存 + cacheDir，同一铃声只解码一次。
 * 任何异常都返回 null，调用方回退到播放原始完整铃声，保证不会没声音。
 */
object RingtoneBeepExtractor {

    private data class Pcm(val sampleRate: Int, val channels: Int, val data: ShortArray)

    private var cachedPath: String? = null
    private var cachedUri: String? = null

    /** 返回只含第一声叮的 WAV 路径；失败返回 null */
    fun getFirstBeepWav(context: Context, uri: Uri): String? {
        val key = uri.toString()
        val path = cachedPath
        if (cachedUri == key && path != null && File(path).exists()) return path

        val pcm = decode(context, uri, maxSeconds = 10) ?: return null
        val beep = firstBeep(pcm) ?: return null

        val file = File(context.cacheDir, "alarm_first_beep.wav")
        return try {
            writeWav(file, pcm.sampleRate, pcm.channels, beep)
            cachedPath = file.absolutePath
            cachedUri = key
            file.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    /** 解码音频前 maxSeconds 秒为 16bit PCM */
    private fun decode(context: Context, uri: Uri, maxSeconds: Int): Pcm? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { trackIndex = i; break }
            }
            if (trackIndex < 0) return null

            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            extractor.selectTrack(trackIndex)

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val pcmBytes = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            val maxFrames = sampleRate * maxSeconds
            var frames = 0
            var eos = false
            try {
                while (!eos && frames < maxFrames) {
                    val inIndex = codec.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex) ?: break
                        buf.clear()
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                    var out = codec.dequeueOutputBuffer(info, 10_000L)
                    while (out != MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (out >= 0) {
                            val ob = codec.getOutputBuffer(out)
                            if (ob != null && info.size > 0) {
                                val chunk = ByteArray(info.size)
                                ob.position(info.offset)
                                ob.get(chunk)
                                pcmBytes.write(chunk)
                                frames += info.size / 2 / channels
                            }
                            val done = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(out, false)
                            if (done) { eos = true; break }
                        }
                        out = codec.dequeueOutputBuffer(info, 0)
                    }
                }
            } finally {
                try { codec.stop() } catch (_: Exception) { }
                try { codec.release() } catch (_: Exception) { }
            }

            val bytes = pcmBytes.toByteArray()
            if (bytes.size < 2 * channels) return null
            val shortCount = bytes.size / 2
            val data = ShortArray(shortCount)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(data)
            return Pcm(sampleRate, channels, data)
        } catch (_: Exception) {
            return null
        } finally {
            extractor.release()
        }
    }

    /** 用 10ms 帧的 RMS 包络找出第一段声音（含自然衰减），返回其 PCM 片段 */
    private fun firstBeep(pcm: Pcm): ShortArray? {
        val ch = pcm.channels
        val frameSamples = max(1, pcm.sampleRate / 100) * ch
        val frameCount = pcm.data.size / frameSamples
        if (frameCount < 12) return null

        val rms = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            var sum = 0.0
            val base = f * frameSamples
            for (i in 0 until frameSamples) {
                val v = pcm.data[base + i].toFloat() / 32768f
                sum += v * v
            }
            rms[f] = sqrt(sum / frameSamples).toFloat()
        }
        val peak = rms.maxOrNull() ?: 0f
        if (peak < 0.01f) return null

        // 起始：能量升到峰值的 15%；结束：连续 20 帧（200ms）低于峰值 5% 视为静音
        val onThreshold = max(0.02f, peak * 0.15f)
        val offThreshold = max(0.008f, peak * 0.05f)
        var start = -1
        for (f in rms.indices) {
            if (rms[f] >= onThreshold) { start = max(0, f - 2); break }  // 前留 20ms
        }
        if (start < 0) return null

        var quiet = 0
        var end = frameCount
        for (f in start until frameCount) {
            if (rms[f] < offThreshold) {
                quiet++
                if (quiet >= 20) { end = f - quiet + 1; break }
            } else {
                quiet = 0
            }
        }
        // 单声最短 0.25s、最长 4s；异常时不会播成一整段
        end = max(end, start + 25)
        end = minOf(end, start + 400, frameCount)
        return pcm.data.copyOfRange(start * frameSamples, end * frameSamples)
    }

    /** 写标准 16bit PCM WAV（44 字节头） */
    private fun writeWav(file: File, sampleRate: Int, channels: Int, pcm: ShortArray) {
        val dataLen = pcm.size * 2
        val byteRate = sampleRate * channels * 2
        val buf = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII)); buf.putInt(36 + dataLen)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII)); buf.putInt(16)
        buf.putShort(1.toShort())                       // PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort((channels * 2).toShort())          // block align
        buf.putShort(16.toShort())                      // bits per sample
        buf.put("data".toByteArray(Charsets.US_ASCII)); buf.putInt(dataLen)
        for (s in pcm) buf.putShort(s)
        FileOutputStream(file).use { it.write(buf.array()) }
    }
}
