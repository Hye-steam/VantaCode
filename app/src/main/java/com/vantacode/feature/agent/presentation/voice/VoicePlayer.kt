package com.vantacode.feature.agent.presentation.voice

import android.media.MediaPlayer
import com.vantacode.core.util.FileLogger
import java.io.File

/**
 * 语音条播放器。
 *
 * 全局只允许一条语音在响：再点另一条时自动停掉上一条。
 * 这个「单实例」约束放在这里而不是 UI 层，是因为多个气泡各自持播放器
 * 会同时出声，而且很难保证在页面切换时全部停干净。
 */
class VoicePlayer {

    private companion object {
        const val TAG = "VoicePlayer"
    }

    private var player: MediaPlayer? = null
    private var currentPath: String? = null

    /** 当前正在播放的文件路径；null 表示没在播。 */
    val playingPath: String? get() = currentPath

    /**
     * 播放一条语音。
     *
     * [onProgress] 回调 0..1 的进度（每 100ms 一次），[onFinish] 在播完时回调。
     * 同一个文件正在播时调用 = 停止（播放/暂停复用同一个按钮）。
     */
    fun toggle(
        path: String,
        onProgress: (Float) -> Unit = {},
        onFinish: () -> Unit = {}
    ) {
        if (currentPath == path) {
            stop()
            return
        }
        stop()

        val file = File(path)
        if (!file.isFile) {
            FileLogger.w(TAG, "语音文件不存在: $path")
            return
        }
        val mp = MediaPlayer()
        try {
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { p ->
                p.start()
                currentPath = path
            }
            mp.setOnCompletionListener {
                stop()
                onFinish()
            }
            mp.setOnErrorListener { _, what, extra ->
                FileLogger.w(TAG, "播放失败 what=$what extra=$extra")
                stop()
                true
            }
            mp.prepareAsync()
            player = mp

            // 进度轮询：MediaPlayer 没有进度回调，只能定时问。
            // 用主线程 Handler 而不是协程，避免页面销毁时协程残留。
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val tick = object : Runnable {
                override fun run() {
                    val p = player
                    if (p == null || currentPath != path) return
                    val dur = runCatching { p.duration }.getOrDefault(-1)
                    val pos = runCatching { p.currentPosition }.getOrDefault(0)
                    if (dur > 0) {
                        onProgress((pos.toFloat() / dur).coerceIn(0f, 1f))
                    }
                    handler.postDelayed(this, 100)
                }
            }
            handler.postDelayed(tick, 100)
        } catch (e: Exception) {
            FileLogger.w(TAG, "播放启动失败", e)
            runCatching { mp.release() }
            player = null
            currentPath = null
        }
    }

    /** 停止并释放。 */
    fun stop() {
        val p = player
        player = null
        currentPath = null
        if (p != null) {
            runCatching { if (p.isPlaying) p.stop() }
            runCatching { p.release() }
        }
    }
}
