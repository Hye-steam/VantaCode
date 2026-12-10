package com.vantacode.feature.agent.presentation.component

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vantacode.feature.agent.domain.tool.browser.BrowserManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 镜像刷新间隔。8 帧/秒够看出画面在动，又不至于把主线程压满。 */
private const val FRAME_INTERVAL_MS = 120L

/** 静止多久后降低刷新频率，省电。 */
private const val IDLE_INTERVAL_MS = 600L

/**
 * 浏览器实时预览卡。
 *
 * 画面来自 **主 WebView 的窗口帧**（PixelCopy），不是另开一个 WebView 重新加载。
 * 这点决定了它是不是真「实时」：
 *
 *   另开 WebView + loadUrl → 只跟 URL，AI 在同一页里滚动/点击时预览纹丝不动，
 *                            而且每次切 URL 都要重新加载，慢一拍
 *   PixelCopy 抓主 WebView 帧 → 与主浏览器画面完全一致，滚动、点击、填表全都同步
 *
 * 代价：需要主 WebView 在窗口里（浏览器面板开着）。面板关掉时抓不到帧，
 * 这时退回显示最后一帧 + 提示用户点「打开标签页」。
 */
@Composable
internal fun BrowserLivePreview(
    browserManager: BrowserManager,
    onOpenInPanel: () -> Unit,
    active: Boolean = true,
    modifier: Modifier = Modifier
) {
    val state by browserManager.state.collectAsState()
    val activeTab = state.activeTab
    val targetUrl = activeTab?.url.orEmpty()

    // 当前显示的画面：运行中由镜像循环不断更新；回合结束后停住。
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    // 抓不到帧（面板没开）时提示用户
    var noFrame by remember { mutableStateOf(false) }

    // 镜像循环：只在 active 时跑，回合结束后自然停止，画面停在最后一帧。
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (isActive) {
            val bmp = browserManager.captureLiveFrame()
            if (bmp != null) {
                frame = bmp
                noFrame = false
                delay(FRAME_INTERVAL_MS)
            } else {
                noFrame = true
                // 抓不到就慢一点重试，别空转
                delay(IDLE_INTERVAL_MS)
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "浏览器",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = activeTab?.title?.takeIf { it.isNotBlank() }
                    ?: targetUrl.ifBlank { "等待打开页面" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!active) {
                Text(
                    text = "已完成",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(6.dp))
            }
            if (active && noFrame) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp
                )
            }
        }

        // 画面区。底色纯白，保证任何情况下都不会透出壁纸。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .aspectRatio(1.6f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
        ) {
            val shot = frame
            when {
                shot != null -> Image(
                    bitmap = shot.asImageBitmap(),
                    contentDescription = activeTab?.title.orEmpty(),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                noFrame -> Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "浏览器面板未打开，看不到实时画面",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Black.copy(alpha = 0.55f)
                    )
                    Text(
                        text = "点下方「打开标签页」即可同步",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Black.copy(alpha = 0.4f)
                    )
                }
                else -> Text(
                    text = "正在同步画面…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Black.copy(alpha = 0.4f),
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenInPanel) {
                Text("打开标签页", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
