package com.vantacode.feature.agent.presentation.component

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.viewinterop.AndroidView
import com.vantacode.feature.agent.domain.tool.browser.BrowserManager
import kotlinx.coroutines.delay

/**
 * 浏览器实时预览卡。
 *
 * 两段式，和 muse 的观感一致：
 *
 *   运行中 → 独立 WebView 实时渲染（画面真的在动）
 *   结束后 → 抓一张静态图，销毁 WebView，卡片继续显示那张图
 *
 * 为什么结束后要抓图而不是留着 WebView：
 * 留着会让一个 WebView 常驻（几十 MB），而且页面在后台还在跑定时器；
 * 直接销毁又会白屏——用户看不到刚才 AI 看了什么。抓图两头都解决。
 *
 * 为什么另开 WebView 而不是镜像主实例：主 WebView 挂在工作台面板上，
 * 同一实例不能同时挂两处；而抓帧方案每次都要把图层切成软件层再重绘，
 * 做成连续预览会持续拖慢主 WebView。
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
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    // 回合结束时抓的静态图。非 null 表示已进入「已完成」态，不再渲染 WebView。
    var snapshot by remember { mutableStateOf<Bitmap?>(null) }
    // 允许渲染 WebView：active 且还没抓图
    val liveMode = active && snapshot == null

    // URL 变化时同步。只在真正变化时导航，AI 连续操作同一页面不会反复刷新。
    LaunchedEffect(targetUrl, liveMode) {
        if (!liveMode) return@LaunchedEffect
        val wv = previewWebView ?: return@LaunchedEffect
        if (targetUrl.isBlank() || targetUrl == loadedUrl) return@LaunchedEffect
        loading = true
        wv.loadUrl(targetUrl)
        loadedUrl = targetUrl
    }

    // 回合结束：抓图后销毁 WebView。
    // 稍等一下再抓，避免抓到刚切换页面时的空白帧。
    LaunchedEffect(active) {
        if (active) {
            // 新一轮开始：清掉旧图，回到实时模式
            snapshot = null
            return@LaunchedEffect
        }
        val wv = previewWebView ?: return@LaunchedEffect
        delay(350)
        snapshot = captureBitmap(wv)
        loading = false
        previewWebView = null
        wv.stopLoading()
        wv.loadUrl("about:blank")
        wv.destroy()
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

        // 画面区：底色不透明，避免壁纸透上来显得发白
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
                liveMode -> AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            // 不透明底色：加载失败时 WebView 默认透明，
                            // 会把 App 壁纸透上来，看起来像白屏。
                            setBackgroundColor(android.graphics.Color.WHITE)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                setSupportZoom(false)
                                builtInZoomControls = false
                                displayZoomControls = false
                                userAgentString = browserManager.state.value.currentUserAgent
                                    .takeIf { it.isNotBlank() } ?: userAgentString
                            }
                            webViewClient = object : WebViewClient() {
                                /** 与主 WebView 同样的 scheme 白名单，防止跳到 baiduboxapp:// 变空白。 */
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?, request: android.webkit.WebResourceRequest?
                                ): Boolean {
                                    val u = request?.url?.toString().orEmpty()
                                    val scheme = u.substringBefore(':', "").lowercase()
                                    return scheme !in PREVIEW_ALLOWED_SCHEMES
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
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
                    update = { /* URL 同步由 LaunchedEffect 负责 */ }
                )
                else -> Text(
                    text = "画面准备中…",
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

    // 离开组合时销毁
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

/**
 * 把 WebView 当前画面抓成 Bitmap。
 *
 * 必须临时切软件层：硬件层下 Canvas 读不到 GPU 帧缓冲，抓出来是全黑。
 * 抓完还原，避免影响后续渲染。
 */
private fun captureBitmap(wv: WebView): Bitmap? = runCatching {
    val w = wv.width
    val h = wv.height
    if (w <= 0 || h <= 0) return null
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val oldLayer = wv.layerType
    wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    try {
        wv.draw(canvas)
    } finally {
        wv.setLayerType(oldLayer, null)
    }
    bmp
}.getOrNull()

/** 预览 WebView 允许加载的 scheme，与 BrowserManager 的白名单保持一致。 */
private val PREVIEW_ALLOWED_SCHEMES =
    setOf("http", "https", "about", "data", "javascript", "file", "blob")
