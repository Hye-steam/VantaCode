package com.vantacode.feature.agent.presentation.component

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.vantacode.feature.agent.domain.tool.browser.BrowserManager

/**
 * 浏览器实时预览卡。
 *
 * AI 调用 browser 工具时嵌在聊天里的只读画面，让用户能看到 AI 正在看什么。
 *
 * 为什么另开一个 WebView 而不是把现有那个镜像过来：
 * 主 WebView 已经挂在工作台面板上，同一实例不能同时挂在两处；
 * 而抓帧方案（screenshot）每次都要把图层切成软件层再重绘，做成连续预览
 * 会持续拖慢主 WebView。独立实例代价是多占几十 MB，但画面是真的在动。
 *
 * 只读：拦截所有交互（点击、滚动、输入都无效），避免用户误操作
 * 干扰 AI 正在进行的自动化。要看真实页面请点「打开标签页」。
 */
@SuppressLint("SetJavaScriptEnabled")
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

    var previewWebView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(false) }
    // 记录已加载的 URL，避免重组时重复 loadUrl（会打断正在加载的页面）
    var loadedUrl by remember { mutableStateOf<String?>(null) }

    // URL 变化时同步。只在真正变化时导航，AI 连续操作同一页面不会反复刷新。
    LaunchedEffect(targetUrl) {
        val wv = previewWebView ?: return@LaunchedEffect
        if (targetUrl.isBlank() || targetUrl == loadedUrl) return@LaunchedEffect
        loading = true
        wv.loadUrl(targetUrl)
        loadedUrl = targetUrl
    }

    // 回合结束：停止继续加载，画面停在最后一帧。
    // 不销毁 WebView——销毁会让卡片变空白，而这里要的就是「保留刚才看到的页面」。
    LaunchedEffect(active) {
        if (!active) {
            loading = false
            previewWebView?.stopLoading()
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // 顶栏：图标 + 标题 + 状态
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
                text = when {
                    targetUrl.isBlank() -> "等待打开页面"
                    loading -> "加载中…"
                    else -> activeTab?.title?.takeIf { it.isNotBlank() } ?: targetUrl
                },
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
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp
                )
            }
        }

        // 画面：16:10 比例，圆角裁切
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .aspectRatio(1.6f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF111111))
        ) {
            if (targetUrl.isBlank()) {
                Text(
                    text = "AI 还没有打开任何页面",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            // 不透明底色：页面加载失败时 WebView 默认透明，
                            // 会把 App 背景壁纸透上来，看起来像白屏/乱码。
                            setBackgroundColor(android.graphics.Color.WHITE)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                // 只读预览：禁用交互相关的设置
                                setSupportZoom(false)
                                builtInZoomControls = false
                                displayZoomControls = false
                                // 用桌面 UA，与主 WebView 的默认行为一致
                                userAgentString = browserManager.state.value.currentUserAgent
                                    .takeIf { it.isNotBlank() } ?: userAgentString
                            }
                            // 所有导航留在预览内，不跳到系统浏览器
                            webViewClient = object : WebViewClient() {
                                /**
                                 * 与主 WebView 同样的 scheme 白名单。
                                 * 百度这类移动站会 redirect 到 baiduboxapp:// 唤起 App，
                                 * 预览 WebView 不拦的话会直接变成空白页。
                                 */
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?, request: android.webkit.WebResourceRequest?
                                ): Boolean {
                                    val u = request?.url?.toString().orEmpty()
                                    val scheme = u.substringBefore(':', "").lowercase()
                                    return scheme !in PREVIEW_ALLOWED_SCHEMES
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                    loading = true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    loading = false
                                }
                            }
                            // 只读：吃掉所有触摸，避免用户误操作干扰 AI
                            setOnTouchListener { _, _ -> true }
                            previewWebView = this
                        }
                    },
                    update = { /* URL 同步由 LaunchedEffect 负责，这里不重复 loadUrl */ }
                )
            }
        }

        // 底部：打开标签页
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

    // 离开组合时销毁，避免后台继续加载耗电
    DisposableEffect(Unit) {
        onDispose {
            previewWebView?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
            previewWebView = null
        }
    }
}

/** 预览 WebView 允许加载的 scheme，与 BrowserManager 的白名单保持一致。 */
private val PREVIEW_ALLOWED_SCHEMES =
    setOf("http", "https", "about", "data", "javascript", "file", "blob")
