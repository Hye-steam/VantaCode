package com.vantacode.feature.agent.presentation.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import compose.icons.FeatherIcons
import compose.icons.feathericons.Pause
import compose.icons.feathericons.Play
import compose.icons.feathericons.X

/**
 * 语音条气泡内容：播放键 + 波形 + 时长。
 *
 * 波形是固定的（录音时算好存库），不随播放进度重绘形状——
 * 只把已播过的部分染深，避免每帧重算路径。
 */
@Composable
internal fun VoiceNoteContent(
    waveform: List<Float>,
    durationMs: Long,
    playing: Boolean,
    progress: Float,
    tint: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clickable { onToggle() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 播放/暂停
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(tint.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (playing) FeatherIcons.Pause else FeatherIcons.Play,
                contentDescription = if (playing) "停止" else "播放",
                tint = tint,
                modifier = Modifier.size(14.dp)
            )
        }
        Spacer(Modifier.width(8.dp))

        VoiceWaveform(
            waveform = waveform,
            progress = progress,
            color = tint,
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
        )
        Spacer(Modifier.width(8.dp))

        Text(
            text = formatVoiceDuration(durationMs),
            style = MaterialTheme.typography.labelMedium,
            color = tint.copy(alpha = 0.8f)
        )
    }
}

/**
 * 波形：每个采样点画一条竖条。
 *
 * 没有波形数据（比如备份恢复后、或旧版本消息）时画一排等高的矮条兜底，
 * 让气泡仍有「这是语音」的视觉特征，而不是一片空白。
 */
@Composable
private fun VoiceWaveform(
    waveform: List<Float>,
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier
) {
    val bars = remember(waveform) {
        if (waveform.isEmpty()) List(24) { 0.35f } else waveform
    }
    Canvas(modifier = modifier) {
        val count = bars.size.coerceAtLeast(1)
        val gap = size.width * 0.35f / count
        val barWidth = (size.width - gap * (count - 1)) / count
        val playedIndex = (progress * count).toInt()
        bars.forEachIndexed { index, raw ->
            val h = (raw.coerceIn(0.12f, 1f)) * size.height
            val top = (size.height - h) / 2f
            drawRoundRect(
                color = if (index < playedIndex) color else color.copy(alpha = 0.35f),
                topLeft = androidx.compose.ui.geometry.Offset(index * (barWidth + gap), top),
                size = androidx.compose.ui.geometry.Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/** 时长文案：「12″」「1′05″」。 */
internal fun formatVoiceDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(1)
    return if (totalSec < 60) {
        "${totalSec}″"
    } else {
        val m = totalSec / 60
        val s = totalSec % 60
        "${m}′${s.toString().padStart(2, '0')}″"
    }
}

/** 录音时的波形采样器：按固定间隔抓振幅，最后压成约 30 个点存库。 */
internal class WaveformSampler(private val targetPoints: Int = 30) {
    private val samples = mutableListOf<Float>()

    fun add(amplitude: Float) {
        samples += amplitude
    }

    /** 压成定长波形串（逗号分隔的 0-100 整数）。 */
    fun encode(): String {
        if (samples.isEmpty()) return ""
        // 按块取峰值：峰值比平均值更能反映说话的节奏，平均值会把语音压成一条平线
        val chunk = (samples.size + targetPoints - 1) / targetPoints
        val out = mutableListOf<Int>()
        samples.chunked(chunk.coerceAtLeast(1)).forEach { group ->
            val peak = group.maxOrNull() ?: 0f
            out += (peak * 100).toInt().coerceIn(0, 100)
        }
        return out.joinToString(",")
    }
}

/**
 * 输入框上方的待发语音条：可试听、可删除。
 *
 * 和消息气泡里的语音条复用同一个 VoiceNoteContent，
 * 差异只在右侧的删除按钮与底色。
 */
@Composable
internal fun PendingVoicePreview(
    path: String,
    durationMs: Long,
    waveform: List<Float>,
    playing: Boolean,
    progress: Float,
    onToggle: () -> Unit,
    onClear: () -> Unit
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(Radius.md)
    ) {
        Row(
            modifier = Modifier.padding(start = Spacing.md, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VoiceNoteContent(
                waveform = waveform,
                durationMs = durationMs,
                playing = playing,
                progress = progress,
                tint = tint,
                onToggle = onToggle,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onClear, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = FeatherIcons.X,
                    contentDescription = "删除语音",
                    tint = tint,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
