package com.vantacode.feature.agent.data.opencode

import com.vantacode.core.util.FileLogger
import com.vantacode.feature.settings.domain.model.AIProviderConfig
import com.vantacode.feature.settings.domain.model.ProviderType
import com.vantacode.feature.settings.domain.repository.AIProviderRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 把内置网关接成普通供应商。
 *
 * 和插件版本的区别只在「谁负责拉起进程」：这里是 App 自己拉，不经过插件运行时。
 * 注册出来的 provider 与用户自建的同权，可以改模型、改 Key、停用。
 */
@Singleton
class OpenCodeProviderRegistrar @Inject constructor(
    private val gateway: OpenCodeGateway,
    private val catalog: OpenCodeModelCatalog,
    private val providerRepository: AIProviderRepository
) {
    companion object {
        private const val TAG = "OpenCodeProvider"
        const val PROVIDER_ID = "opencode-free"
        const val PROVIDER_NAME = "OpenCode 免费模型"
    }

    /**
     * 启动网关并注册供应商。
     *
     * 只在供应商不存在时插入：用户可能改过模型列表或干脆不想要这家，
     * 每次启动都覆盖会把使用者的修改回滚掉。
     */
    suspend fun ensureRegistered() {
        if (!gateway.available()) {
            FileLogger.i(TAG, "当前设备不支持内置网关（${if (!OpenCodeGateway.supported()) "非 arm64" else "二进制缺失"}）")
            return
        }

        gateway.start()

        // 等网关真正开始监听。上游冷启动约 2-5 秒，这里留 20 秒余量。
        val ready = withTimeoutOrNull(20_000) {
            while (true) {
                val models = catalog.fetch()
                if (models.isNotEmpty()) return@withTimeoutOrNull models
                delay(1000)
            }
            @Suppress("UNREACHABLE_CODE")
            emptyList()
        }

        val models = ready.orEmpty()
        if (models.isEmpty()) {
            // 网关没起来也照常注册：用户开 App 后可能网络恢复，
            // 留一条可用的 provider 比让它凭空消失更好。
            FileLogger.w(TAG, "网关未在超时内就绪，仍注册供应商以便后续恢复")
        }

        val existing = providerRepository.getProviderById(PROVIDER_ID)
        if (existing != null) {
            // 已有记录：模型拉到了就补上，不动用户改过的其他字段。
            // 上一次启动可能因网关没就绪而留下空列表，这里必须能补。
            if (models.isNotEmpty()) {
                providerRepository.updateModels(PROVIDER_ID, models)
                // 没选过模型时补一个默认值，否则界面上是空的
                if (existing.selectedModel.isBlank() && existing.defaultModel.isBlank()) {
                    providerRepository.setSelectedModel(PROVIDER_ID, models.first())
                }
            }
            // 这两个开关一旦被打开必然 404（实测：useFullUrl 把请求发到 baseUrl 本身，
            // useResponseApi 换用 input 请求体，网关都返回 404 page not found）。
            // 只纠这两个字段，其余用户设置一律不动。
            if (existing.useFullUrl || existing.useResponseApi) {
                providerRepository.saveProvider(
                    existing.copy(useFullUrl = false, useResponseApi = false)
                )
                FileLogger.i(TAG, "已纠正 useFullUrl/useResponseApi（会导致 404）")
            }
            return
        }

        providerRepository.saveProvider(
            AIProviderConfig(
                id = PROVIDER_ID,
                name = PROVIDER_NAME,
                type = ProviderType.OPENAI,
                apiKey = OpenCodeGateway.PLACEHOLDER_KEY,
                baseUrl = OpenCodeGateway.BASE_URL,
                defaultModel = models.firstOrNull() ?: "",
                models = models,
                // 这两个开关对本地网关必然导致 404：
                // useFullUrl 会把请求直接发到 baseUrl 本身（网关没这个路由），
                // useResponseApi 会把请求体换成 input 格式（网关返回 404 page not found）。
                useFullUrl = false,
                useResponseApi = false
            )
        )
        FileLogger.i(TAG, "已注册内置供应商，模型 ${models.size} 个")
    }
}
