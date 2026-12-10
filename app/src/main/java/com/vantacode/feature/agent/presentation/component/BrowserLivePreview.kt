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

/**
 * 浏览器预览卡：回合结束后显示一张静态截图。
 *
 * 不做实时镜像。原因是实测确定的：
 *
 *   面板收起时 WebView 挂在 1x1、alpha 0.001 的 hiddenHost 上，Chromium 判定
 *   页面 hidden 后停止合成器出帧。此时 requestAnimationFrame 不回调，PixelCopy
 *   只能拿到未光栅化的背景色或上一次合成的陈旧帧，等待再久也不恢复。
 *
 * 所以改成回合结束抓一张图。抓图走 LAYER_TYPE_SOFTWARE 软件重绘，不依赖合成器，
 * hidden 状态下照样能画出来——这也是 browser 工具 screenshot 动作一直可用的原因。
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

    var snapshot by remember { mutableStateOf<Bitmap?>(null) }
    var capturing by remember { mutableStateOf(false) }

    // 回合结束抓图。抓图前 WebView 必须还在组合里，所以这里不控制渲染，
    // 只负责「拿到图就换成静态图」。
    LaunchedEffect(active) {
        if (active) {
            // 新一轮：清掉旧图，回到实时占位
            snapshot = null
            return@LaunchedEffect
        }
        if (snapshot != null) return@LaunchedEffect
        capturing = true
        // 等页面收尾，避免抓到刚跳转的空帧
        delay(300)
        snapshot = browserManager.screenshot()?.let { img ->
            runCatching {
                val bytes = android.util.Base64.decode(img.base64Data, android.util.Base64.DEFAULT)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }
        capturing = false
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
            if (capturing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp
                )
            }
        }

        // 画面区。底色纯白，任何情况下都不透壁纸。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .aspectRatio(1.6f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
        ) {
            val shot = snapshot
            when {
                shot != null -> Image(
                    bitmap = shot.asImageBitmap(),
                    contentDescription = activeTab?.title.orEmpty(),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                targetUrl.isBlank() -> Text(
                    text = "AI 还没有打开任何页面",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Black.copy(alpha = 0.4f),
                    modifier = Modifier.align(Alignment.Center)
                )
                capturing -> Text(
                    text = "正在截图…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Black.copy(alpha = 0.4f),
                    modifier = Modifier.align(Alignment.Center)
                )
                else -> Text(
                    text = "回合结束后显示画面",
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
