package com.vantacode.feature.plugin.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vantacode.core.util.FileLogger
import com.vantacode.feature.plugin.data.index.NoMatchingReleaseException
import com.vantacode.feature.plugin.data.index.PluginIndexClient
import com.vantacode.feature.plugin.data.index.PluginIndexDefaults
import com.vantacode.feature.plugin.data.index.PluginIndexException
import com.vantacode.feature.plugin.data.index.PluginIndexPlugin
import com.vantacode.feature.plugin.data.index.PluginIndexSource
import com.vantacode.feature.plugin.data.index.PluginOfficialRepositories
import com.vantacode.feature.plugin.data.index.PluginIndexSourceRepository
import com.vantacode.feature.plugin.domain.PluginError
import com.vantacode.feature.plugin.domain.PluginInstallOrigin
import com.vantacode.feature.plugin.domain.PluginManager
import com.vantacode.feature.plugin.domain.PluginPreview
import com.vantacode.feature.plugin.domain.PluginPreviewResult
import com.vantacode.feature.plugin.domain.PluginTextTranslator
import com.vantacode.feature.plugin.domain.SemVer
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PluginStoreItem(
    val plugin: PluginIndexPlugin,
    val source: PluginIndexSource,
    val installedVersion: String?,
    val updateAvailable: Boolean,
    val compatible: Boolean,
    /** 插件源码仓库是否归属 AiCode 官方账号。 */
    val official: Boolean
)

data class PluginStorePreview(
    val preview: PluginPreview,
    val origin: PluginInstallOrigin,
    val expectedRepository: String?,
    val sourceLabel: String,
    val officialSource: Boolean
)

enum class PluginStoreErrorCode {
    NETWORK,
    INVALID_INDEX,
    NO_COMPATIBLE_RELEASE,
    DOWNLOAD_FAILED,
    PREVIEW_FAILED
}

data class PluginStoreError(
    val code: PluginStoreErrorCode,
    val detail: String? = null,
    val pluginError: PluginError? = null,
    /** 安装/下载错误所属的插件；索引错误为 null。 */
    val pluginId: String? = null
)

/** 安装阶段：先测速选线路，再下载。 */
enum class PluginInstallStage { IDLE, PROBING, DOWNLOADING }

data class PluginStoreUiState(
    /** 首次读取来源前就显示加载态，避免先闪一下空列表。 */
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val sources: List<PluginIndexSource> = emptyList(),
    val items: List<PluginStoreItem> = emptyList(),
    /** 每个已安装插件可用的最高版本更新条目；供已安装页展示「可更新」。 */
    val updatesByPluginId: Map<String, PluginStoreItem> = emptyMap(),
    val error: PluginStoreError? = null,
    val installingPluginId: String? = null,
    val installStage: PluginInstallStage = PluginInstallStage.IDLE,
    /** 下载进度 0f..1f；未知总长时为 null。 */
    val downloadProgress: Float? = null,
    /** 已下载字节数；总长未知（镜像多为 chunked）时用它给出「已下载多少」的反馈。 */
    val downloadedBytes: Long? = null,
    val preview: PluginStorePreview? = null,
    /** 已翻译的文本，key 为插件 id。只在内存里生效，不写回索引。 */
    val translations: Map<String, PluginTextTranslator.Result> = emptyMap(),
    /** 翻译中的已完成条数与总数；null 表示未在翻译。 */
    val translatingProgress: Pair<Int, Int>? = null,
    /** 翻译失败提示；成功后清空。 */
    val translateError: String? = null,
    /** 一次性提示（如「已是中文」），UI 消费后置空。 */
    val translateHint: String? = null
)

@HiltViewModel
class PluginStoreViewModel @Inject constructor(
    private val client: PluginIndexClient,
    private val sourceRepository: PluginIndexSourceRepository,
    private val manager: PluginManager,
    private val textTranslator: PluginTextTranslator
) : ViewModel() {

    private val _state = MutableStateFlow(PluginStoreUiState())
    val state: StateFlow<PluginStoreUiState> = _state.asStateFlow()

    /** 一次加载结束后要提示的失败来源数；仅在用户下拉刷新或确实有来源失败时发送。 */
    private val _refreshResult = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val refreshResult: SharedFlow<Int> = _refreshResult.asSharedFlow()

    /** 来源地址列表变化时才重新拉取；markFetched 等只改时间戳的写入不会触发加载。 */
    private var loadedUrls: List<String>? = null
    private var loadToken = 0

    init {
        viewModelScope.launch {
            sourceRepository.sources.collect { sources ->
                _state.update { it.copy(sources = sources) }
                val urls = sources.map { it.indexUrl }
                if (urls != loadedUrls) {
                    loadedUrls = urls
                    loadAll(force = false)
                }
            }
        }
        viewModelScope.launch {
            manager.plugins.collect { installed ->
                val versions = installed.associate { it.id to it.record.version }
                _state.update { current ->
                    val updatedItems = current.items.map { item ->
                        val version = versions[item.plugin.id]
                        item.copy(
                            installedVersion = version,
                            updateAvailable = isNewer(item.plugin.version, version)
                        )
                    }
                    current.copy(
                        items = updatedItems,
                        updatesByPluginId = updatesOf(updatedItems)
                    )
                }
            }
        }
    }

    fun refresh() {
        loadAll(force = true)
    }

    /**
     * 把商店里还是英文的插件描述翻成中文。
     *
     * 只处理当前语言下取到的文本不含中文的条目；已翻过的跳过，
     * 所以重复点击不会重复计费。
     */
    fun translateToChinese(languageTag: String) {
        if (_state.value.translatingProgress != null) return
        val pending = _state.value.items.filter { item ->
            !_state.value.translations.containsKey(item.plugin.id) &&
                !hasCjk(item.plugin.description.resolve(languageTag))
        }
        if (pending.isEmpty()) {
            // 全是中文时也要给反馈，否则点下去没反应会被当成按钮坏了
            _state.update {
                it.copy(
                    translateError = null,
                    translateHint = if (_state.value.translations.isEmpty()) "已是中文，无需翻译" else "已全部翻译完成"
                )
            }
            return
        }
        _state.update { it.copy(translatingProgress = 0 to pending.size, translateError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                textTranslator.translate(
                    items = pending.map {
                        PluginTextTranslator.Item(
                            id = it.plugin.id,
                            name = it.plugin.name.resolve(languageTag),
                            description = it.plugin.description.resolve(languageTag)
                        )
                    },
                    onProgress = { done, total ->
                        _state.update { it.copy(translatingProgress = done to total) }
                    }
                )
            }.getOrElse { e ->
                FileLogger.w(TAG, "翻译插件描述失败", e)
                _state.update {
                    it.copy(
                        translatingProgress = null,
                        translateError = e.message ?: "翻译失败"
                    )
                }
                return@launch
            }
            _state.update {
                it.copy(
                    translations = it.translations + result,
                    translatingProgress = null,
                    translateError = null
                )
            }
        }
    }

    private fun hasCjk(text: String): Boolean = text.any { ch ->
        ch.code in 0x4E00..0x9FFF
    }

    /** UI 展示完一次性提示后调用，避免旋转屏幕时反复弹。 */
    fun consumeTranslateHint() {
        _state.update { it.copy(translateHint = null, translateError = null) }
    }

    /** 按来源顺序依次拉取，条目也按来源顺序叠加；单个来源失败时保留它上次的条目。 */
    private fun loadAll(force: Boolean) {
        val sources = _state.value.sources
        if (sources.isEmpty()) return
        val token = ++loadToken
        _state.update { it.copy(loading = true, refreshing = it.items.isNotEmpty(), error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val installed = manager.plugins.value.associate { it.id to it.record.version }
            val previous = _state.value.items.groupBy { it.source.id }
            val items = mutableListOf<PluginStoreItem>()
            var firstError: PluginStoreError? = null
            var failureCount = 0
            sources.forEach { source ->
                val result = runCatching { client.fetchIndex(source, forceRefresh = force) }
                    .recoverCatching { e ->
                        // GitHub 仓库页面被规范成 main 分支的索引；默认分支是 master 时回退再试一次。
                        val fallback = PluginIndexDefaults.fallbackIndexUrl(source.indexUrl) ?: throw e
                        client.fetchIndex(source.copy(indexUrl = fallback), forceRefresh = true)
                    }
                if (token != loadToken) return@launch
                result.onSuccess { snapshot ->
                    items += snapshot.index.plugins.map { plugin ->
                        val installedVersion = installed[plugin.id]
                        PluginStoreItem(
                            plugin = plugin,
                            source = source,
                            installedVersion = installedVersion,
                            updateAvailable = isNewer(plugin.version, installedVersion),
                            compatible = client.isCompatible(plugin),
                            official = PluginOfficialRepositories.isOfficial(plugin.repository)
                        )
                    }
                    if (!snapshot.stale) {
                        sourceRepository.markFetched(source.id, snapshot.fetchedAt)
                    }
                }.onFailure { e ->
                    FileLogger.w(TAG, "读取插件索引失败: ${source.id}", e)
                    failureCount++
                    if (firstError == null) {
                        firstError = PluginStoreError(
                            code = if (e is PluginIndexException) {
                                PluginStoreErrorCode.INVALID_INDEX
                            } else {
                                PluginStoreErrorCode.NETWORK
                            },
                            detail = e.message
                        )
                    }
                    items += previous[source.id].orEmpty()
                }
            }
            _state.update {
                it.copy(
                    loading = false,
                    refreshing = false,
                    items = items,
                    updatesByPluginId = updatesOf(items),
                    error = firstError
                )
            }
            if (force || failureCount > 0) {
                _refreshResult.tryEmit(failureCount)
            }
        }
    }

    fun install(item: PluginStoreItem) {
        if (!item.compatible) return
        if (_state.value.installingPluginId != null) return
        _state.update {
            it.copy(
                installingPluginId = item.plugin.id,
                installStage = PluginInstallStage.PROBING,
                error = null
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val asset = client.resolveRelease(item.plugin)
                // 先把候选线路测出来，界面上能看到「正在检测线路」这一段。
                val candidates = client.rankCandidates(asset)
                _state.update { it.copy(installStage = PluginInstallStage.DOWNLOADING) }
                _state.update { it.copy(downloadProgress = null, downloadedBytes = null) }
                val onProgress: (Long, Long) -> Unit = { received, total ->
                    _state.update {
                        it.copy(
                            downloadProgress = if (total > 0) {
                                (received.toFloat() / total).coerceIn(0f, 1f)
                            } else null,
                            downloadedBytes = received
                        )
                    }
                }
                val packageFile = try {
                    client.download(asset, candidates, onProgress)
                } catch (e: Exception) {
                    // 本地索引缓存指向已被同步脚本删掉的旧包时，镜像全 404；
                    // 此时强制重拉一次索引，用新地址重试，而不是让用户手动下拉刷新。
                    if (!e.message.orEmpty().contains("404")) throw e
                    FileLogger.w(TAG, "插件包 404，刷新索引后重试: ${item.plugin.id}")
                    val fresh = client.fetchIndex(item.source, forceRefresh = true).index.plugins
                        .firstOrNull { it.id == item.plugin.id } ?: throw e
                    val retryAsset = client.resolveRelease(fresh)
                    client.download(retryAsset, client.rankCandidates(retryAsset), onProgress)
                }
                _state.update { it.copy(downloadProgress = null, downloadedBytes = null) }
                // 预览会把包完整读一遍，读完就没用了。不删的话 cacheDir 里
                // 会随每次安装/更新一直累积（单包几百 KB），且从不回收。
                val result = try {
                    packageFile.file.inputStream().use { manager.preview(it) }
                } finally {
                    packageFile.file.delete()
                }
                when (result) {
                    is PluginPreviewResult.Ready -> {
                        val preview = result.preview
                        val manifestVersion = preview.manifest.version.toString()
                        // repository 与 publisher 都不参与比对：
                        // 商店把包重新托管到自己的仓库后地址本就不同；
                        // 索引里的 author 为了兼容旧客户端会转成 ASCII，与包内清单写的中文
                        // publisher 不可能逐字相等。id 与 version 足以确认是同一个包。
                        if (preview.manifest.id != item.plugin.id ||
                            asset.version != manifestVersion
                        ) {
                            manager.discard(preview.token)
                            _state.update {
                                it.copy(
                                    installingPluginId = null,
                                    installStage = PluginInstallStage.IDLE,
                                    error = PluginStoreError(
                                        code = PluginStoreErrorCode.PREVIEW_FAILED,
                                        pluginId = item.plugin.id
                                    )
                                )
                            }
                            return@launch
                        }
                        // 商店自己的索引已经托管并审计过包，不再要求使用者手抄仓库地址；
                        // 只有来自第三方索引源的插件才走「确认来源」流程。
                        val official = item.source.official || item.official
                        _state.update {
                            it.copy(
                                installingPluginId = null,
                                installStage = PluginInstallStage.IDLE,
                                preview = PluginStorePreview(
                                    preview = preview,
                                    origin = PluginInstallOrigin(
                                        kind = PluginInstallOrigin.KIND_INDEX,
                                        sourceId = item.source.id,
                                        sourceName = item.source.name,
                                        indexUrl = item.source.indexUrl,
                                        repository = item.plugin.repository,
                                        official = official
                                    ),
                                    // 索引里已给出仓库地址并随来源一起记录，不再要求使用者手抄一遍。
                                    expectedRepository = null,
                                    sourceLabel = item.source.name,
                                    officialSource = item.source.official
                                )
                            )
                        }
                    }
                    is PluginPreviewResult.Failed -> _state.update {
                        it.copy(
                            installingPluginId = null,
                            installStage = PluginInstallStage.IDLE,
                            error = PluginStoreError(
                                code = PluginStoreErrorCode.PREVIEW_FAILED,
                                pluginError = result.errors.firstOrNull(),
                                pluginId = item.plugin.id
                            )
                        )
                    }
                }
            } catch (e: NoMatchingReleaseException) {
                _state.update {
                    it.copy(
                        installingPluginId = null,
                        installStage = PluginInstallStage.IDLE,
                        error = PluginStoreError(
                            code = PluginStoreErrorCode.NO_COMPATIBLE_RELEASE,
                            detail = e.message,
                            pluginId = item.plugin.id
                        )
                    )
                }
            } catch (e: Exception) {
                FileLogger.w(TAG, "下载插件失败: ${item.plugin.id}", e)
                _state.update {
                    it.copy(
                        installingPluginId = null,
                        installStage = PluginInstallStage.IDLE,
                        error = PluginStoreError(
                            code = PluginStoreErrorCode.DOWNLOAD_FAILED,
                            detail = e.message,
                            pluginId = item.plugin.id
                        )
                    )
                }
            }
        }
    }

    fun consumePreview() {
        _state.update { it.copy(preview = null) }
    }

    private fun isNewer(candidate: String?, installed: String?): Boolean {
        if (candidate == null || installed == null) return false
        val left = SemVer.parse(candidate) ?: return false
        val right = SemVer.parse(installed) ?: return false
        return left > right
    }

    /** 每个插件取一个可用的最高版本，同一插件出现在多个来源时只提示一次。 */
    private fun updatesOf(items: List<PluginStoreItem>): Map<String, PluginStoreItem> =
        items.asSequence()
            .filter { it.updateAvailable && it.compatible }
            .groupBy { it.plugin.id }
            .mapValues { (_, candidates) ->
                candidates.maxByOrNull { item ->
                    item.plugin.version?.let(SemVer::parse) ?: SemVer(0, 0, 0)
                }!!
            }

    private companion object {
        const val TAG = "PluginStoreViewModel"
    }
}
