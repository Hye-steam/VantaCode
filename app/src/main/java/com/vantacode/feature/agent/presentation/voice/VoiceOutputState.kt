package com.vantacode.feature.agent.presentation.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * 语音朗读的可复用状态机。
 *
 * 与 [rememberVoiceInput] 对称：那边管「用户说」，这边管「AI 说」。
 * 调用方拿到 [isSpeaking] 与 [speak] / [stop]，自己决定入口放在哪。
 */
@Composable
internal fun rememberVoiceOutput(): VoiceOutputState {
    val context = LocalContext.current
    // remember 而不是单例：朗读是页面级能力，离开聊天页就该停
    val manager = remember { VoiceOutputManager(context) }

    var isSpeaking by remember { mutableStateOf(false) }
    var isAvailable by remember { mutableStateOf(manager.available) }
    // 当前正在朗读的消息 id：气泡据此把「朗读」图标换成「停止」
    var speakingMessageId by remember { mutableStateOf<String?>(null) }

    // 页面离开时停掉并释放引擎，否则退出聊天页后还在念
    DisposableEffect(Unit) {
        onDispose {
            manager.stop()
            manager.release()
        }
    }

    val speak: (String, String?) -> Unit = { text, messageId ->
        manager.ensureReady { ok ->
            isAvailable = ok
            if (ok) {
                speakingMessageId = messageId
                isSpeaking = true
                manager.speak(text) {
                    // 读完了自然回到未朗读态
                    isSpeaking = false
                    speakingMessageId = null
                }
            }
        }
    }

    val stop: () -> Unit = {
        manager.stop()
        isSpeaking = false
        speakingMessageId = null
    }

    return VoiceOutputState(
        isSpeaking = isSpeaking,
        isAvailable = isAvailable,
        speakingMessageId = speakingMessageId,
        speak = speak,
        stop = stop
    )
}

/** [rememberVoiceOutput] 暴露给 UI 的状态。 */
internal data class VoiceOutputState(
    val isSpeaking: Boolean,
    val isAvailable: Boolean,
    /** 当前正在朗读的消息 id；null 表示没在朗读。 */
    val speakingMessageId: String?,
    /** 朗读一段文本；messageId 用于让对应气泡显示「停止」。 */
    val speak: (text: String, messageId: String?) -> Unit,
    val stop: () -> Unit
)
