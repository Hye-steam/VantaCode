package com.vantacode.feature.agent.presentation.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import compose.icons.FeatherIcons
import compose.icons.feathericons.Mic
import compose.icons.feathericons.MicOff

/**
 * 「按住说话」按钮。
 *
 * 用 press/release 而不是点击：语音条是「按多久录多久」，
 * 单击无法表达时长，也无法做「上滑取消」。
 *
 * 取消手势（上滑）没有做进这个按钮，而是由调用方的悬浮提示层处理——
 * 手指按住后会移出按钮边界，事件收不到，必须在全屏遮罩上监听。
 */
@Composable
internal fun VoiceRecordButton(
    enabled: Boolean,
    recording: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeColor = MaterialTheme.colorScheme.error
    val idleColor = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .size(36.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        onPress()
                        // 等抬手；无论用户在哪抬手都会回到这里
                        tryAwaitRelease()
                        onRelease()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .background(
                    if (recording) activeColor.copy(alpha = 0.18f)
                    else MaterialTheme.colorScheme.surfaceVariant,
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (recording) FeatherIcons.MicOff else FeatherIcons.Mic,
                contentDescription = if (recording) "正在录音" else "按住说话",
                tint = if (recording) activeColor else idleColor,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}
