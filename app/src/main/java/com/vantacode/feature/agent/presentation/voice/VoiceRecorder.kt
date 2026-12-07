package com.vantacode.feature.agent.presentation.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import com.vantacode.core.util.FileLogger
import java.io.File

/**
 * 语音条录音器。
 *
 * 与语音输入（[VoiceInputManager]）的区别：那个是「边说边转文字」，
 * 这个是「录成音频文件发出去」。两者用不同 API，互不干扰。
 *
 * 编码选 AAC-LC / .m4a：Android 原生支持播放，体积约为 PCM 的 1/10，
 * 一条 30 秒的语音约 60KB。
 */
class VoiceRecorder(
    private val context: Context
) {
    private companion object {
        const val TAG = "VoiceRecorder"
        /** 采样率 16k 对人声足够，且体积小。 */
        const val SAMPLE_RATE = 16000
        const val BIT_RATE = 32000
        /** 最短录音时长：小于这个值当作误触，直接丢弃。 */
        const val MIN_DURATION_MS = 500L
    }

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAt = 0L

    /** 录音文件目录：放 filesDir 下，随 App 卸载清理，不进用户可见相册。 */
    private fun audioDir(): File = File(context.filesDir, "voice-notes").apply { mkdirs() }

    val isRecording: Boolean get() = recorder != null

    /**
     * 开始录音。
     *
     * 返回 false 表示启动失败（通常是麦克风被占用或没有权限）。
     */
    fun start(): Boolean {
        if (recorder != null) return false
        val file = File(audioDir(), "vn-${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(SAMPLE_RATE)
            r.setAudioEncodingBitRate(BIT_RATE)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            outputFile = file
            startedAt = System.currentTimeMillis()
            true
        } catch (e: Exception) {
            FileLogger.w(TAG, "录音启动失败", e)
            runCatching { r.release() }
            runCatching { file.delete() }
            recorder = null
            outputFile = null
            false
        }
    }

    /** 录音过程中的音量（0..1），供 UI 画电平条。取不到时返回 0。 */
    fun amplitude(): Float {
        val r = recorder ?: return 0f
        return runCatching {
            // getMaxAmplitude 返回 0..32767
            (r.maxAmplitude / 32767f).coerceIn(0f, 1f)
        }.getOrDefault(0f)
    }

    /**
     * 结束录音。
     *
     * [cancelled] 为 true 时直接删除文件不返回结果（用户上滑取消）。
     * 返回录好的文件与时长；太短或失败时返回 null。
     */
    fun stop(cancelled: Boolean): RecordedAudio? {
        val r = recorder ?: return null
        val file = outputFile
        val duration = System.currentTimeMillis() - startedAt
        recorder = null
        outputFile = null

        val stopped = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }

        if (cancelled || !stopped || file == null || duration < MIN_DURATION_MS || !file.isFile || file.length() == 0L) {
            file?.let { runCatching { it.delete() } }
            return null
        }
        return RecordedAudio(file = file, durationMs = duration)
    }

    /** 放弃当前录音并清理。 */
    fun cancel() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        runCatching { r.release() }
        outputFile?.let { runCatching { it.delete() } }
        outputFile = null
    }

    /** 删除一条已发出的语音文件（消息被删时调用）。 */
    fun deleteFile(path: String) {
        runCatching { File(path).takeIf { it.isFile }?.delete() }
    }
}

/** 一段录好的语音。 */
data class RecordedAudio(
    val file: File,
    /** 录音时长（毫秒）。用墙钟差值而非 MediaPlayer 解析，避免多一次 IO。 */
    val durationMs: Long
)
