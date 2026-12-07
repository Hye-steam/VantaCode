package com.vantacode.feature.agent.presentation.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.vantacode.core.util.FileLogger
import java.util.Locale
import java.util.UUID

/**
 * AI 回复的语音朗读。
 *
 * 用系统 TextToSpeech：不联网、不产生费用，音质取决于手机自带引擎。
 * 与语音输入（[VoiceInputManager]）对称——那里用系统 SpeechRecognizer。
 *
 * 和 VoiceInputManager 一样不走 Hilt，由 Composable 里 remember 创建：
 * 它是纯 UI 侧的东西，没必要进 DI 图。
 *
 * 朗读时要先把 Markdown 洗成纯文本，否则会把井号、星号、反引号一起念出来。
 */
class VoiceOutputManager(
    private val context: Context
) {
    private companion object {
        const val TAG = "VoiceOutputManager"
        /** 单段最大字符数：过长的文本一次性灌进去，部分引擎会直接截断或卡住。 */
        const val MAX_CHUNK_CHARS = 3000
    }

    private var tts: TextToSpeech? = null
    private var initializing = false
    private var ready = false

    /** 初始化是否成功；失败时 UI 应隐藏朗读入口。 */
    @Volatile
    var available: Boolean = false
        private set

    private var onDone: (() -> Unit)? = null

    /** 惰性初始化：第一次朗读时才拉起引擎，避免 App 启动就占一份音频资源。 */
    fun ensureReady(onResult: (Boolean) -> Unit) {
        if (ready) {
            onResult(true)
            return
        }
        if (initializing) {
            // 并发调用时直接失败，由调用方提示「稍后再试」，避免排队等待的复杂度
            onResult(false)
            return
        }
        initializing = true
        val engine = runCatching { TextToSpeech(context.applicationContext, ::onInit) }.getOrNull()
        if (engine == null) {
            initializing = false
            available = false
            FileLogger.w(TAG, "TextToSpeech 创建失败")
            onResult(false)
            return
        }
        tts = engine
        // onInit 是异步的，这里只能把结果交给回调；用一次性标志避免重复通知
        pendingResult = onResult
    }

    private var pendingResult: ((Boolean) -> Unit)? = null

    private fun onInit(status: Int) {
        val ok = status == TextToSpeech.SUCCESS
        ready = ok
        available = ok
        initializing = false
        if (!ok) {
            FileLogger.w(TAG, "TTS 初始化失败，status=$status")
        } else {
            tts?.let { engine ->
                runCatching {
                    engine.language = Locale.getDefault()
                }.onFailure {
                    // 系统没装对应语言的语音包时 setLanguage 返回 LANG_MISSING_DATA；
                    // 保持引擎默认语言，至少能读出来
                    FileLogger.w(TAG, "设置语言失败，保留引擎默认", it)
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        onDone?.invoke()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        FileLogger.w(TAG, "朗读失败 utteranceId=$utteranceId")
                    }
                })
            }
        }
        pendingResult?.invoke(ok)
        pendingResult = null
    }

    /**
     * 朗读一段文本。
     *
     * [completion] 在读完时回调；中途调用 [stop] 会取消，不再回调。
     */
    fun speak(rawText: String, completion: (() -> Unit)? = null) {
        val engine = tts
        if (engine == null || !ready) {
            FileLogger.w(TAG, "引擎未就绪，忽略朗读请求")
            return
        }
        val text = toSpeechText(rawText)
        if (text.isBlank()) return

        onDone = completion
        // 长文本分块：单次 speak 灌几万字，多数引擎会截断或直接不出声。
        // QUEUE_ADD 保证按顺序念完，块之间无缝。
        val chunks = text.chunked(MAX_CHUNK_CHARS)
        chunks.forEachIndexed { index, chunk ->
            val id = "vc-${UUID.randomUUID()}"
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val result = runCatching {
                engine.speak(chunk, mode, null, id)
            }.getOrDefault(TextToSpeech.ERROR)
            if (result == TextToSpeech.ERROR) {
                FileLogger.w(TAG, "speak 返回错误，chunk=$index")
                onDone = null
                return
            }
        }
    }

    /** 立即停止并清空队列。 */
    fun stop() {
        onDone = null
        runCatching { tts?.stop() }
    }

    /** 页面销毁时释放引擎。 */
    fun release() {
        onDone = null
        ready = false
        available = false
        runCatching { tts?.shutdown() }
        tts = null
    }

    /**
     * Markdown → 可朗读的纯文本。
     *
     * 只处理会造成「念出来很怪」的部分：代码块整体跳过（念代码没意义且极长），
     * 去掉标记符号，链接只保留文字。表格压成一句提示，不逐格念。
     */
    internal fun toSpeechText(markdown: String): String {
        var s = markdown

        // 代码块整段丢掉：念出来是噪音，而且往往占全文一半
        s = s.replace(Regex("(?s)```.*?```"), " 代码块 ")
        // 行内代码去掉反引号保留内容（变量名、命令还是值得念的）
        s = s.replace(Regex("`([^`]*)`"), "$1")
        // 图片整段丢掉
        s = s.replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), " ")
        // 链接只留文字
        s = s.replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        // 标题井号
        s = s.replace(Regex("(?m)^#{1,6}\\s*"), "")
        // 表格分隔行整行去掉
        s = s.replace(Regex("(?m)^\\s*\\|?[\\s:-]*\\|[\\s:|-]*$"), "")
        // 表格竖线换成分隔
        s = s.replace("|", "，")
        // 强调与删除线标记
        s = s.replace(Regex("\\*\\*([^*]*)\\*\\*"), "$1")
        s = s.replace(Regex("__([^_]*)__"), "$1")
        s = s.replace(Regex("(?<![*\\w])\\*([^*\\n]+)\\*(?![*\\w])"), "$1")
        s = s.replace(Regex("~~([^~]*)~~"), "$1")
        // 引用块标记
        s = s.replace(Regex("(?m)^\\s*>\\s?"), "")
        // 列表标记，念的时候不需要「减号」
        s = s.replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
        s = s.replace(Regex("(?m)^\\s*\\d+\\.\\s+"), "")
        // 分割线
        s = s.replace(Regex("(?m)^\\s*[-*_]{3,}\\s*$"), "")
        // HTML 标签
        s = s.replace(Regex("<[^>]+>"), " ")
        // 连续空白归一
        s = s.replace(Regex("[ \\t]+"), " ")
        s = s.replace(Regex("\\n{3,}"), "\n\n")

        return s.trim()
    }
}
