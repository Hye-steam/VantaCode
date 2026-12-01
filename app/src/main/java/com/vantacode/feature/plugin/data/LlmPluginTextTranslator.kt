package com.vantacode.feature.plugin.data

import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.data.remote.anthropic.AnthropicApi
import com.vantacode.feature.agent.data.remote.gemini.GeminiApi
import com.vantacode.feature.agent.data.remote.openai.OpenAIApi
import com.vantacode.feature.agent.domain.model.AgentMessage
import com.vantacode.feature.agent.domain.provider.AIProvider
import com.vantacode.feature.agent.domain.provider.AnthropicAdapter
import com.vantacode.feature.agent.domain.provider.GeminiAdapter
import com.vantacode.feature.agent.domain.provider.OpenAIAdapter
import com.vantacode.feature.plugin.domain.PluginTextTranslator
import com.vantacode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.vantacode.feature.settings.domain.model.AIProviderConfig
import com.vantacode.feature.settings.domain.model.ProviderType
import com.vantacode.feature.settings.domain.repository.AIProviderRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 用用户已配置的模型翻译商店文本。
 *
 * 复用与聊天相同的 provider 装配路径，但不碰会话状态：翻译是一次性短请求，
 * 不该出现在会话历史或计费面板的对话记录里。
 *
 * 并发刻意压到 3：商店里几十个插件同时发请求很容易撞上游的速率限制，
 * 反而让一部分失败。
 */
@Singleton
class LlmPluginTextTranslator @Inject constructor(
    private val aiProviderRepository: AIProviderRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val openAIApi: OpenAIApi,
    private val anthropicApi: AnthropicApi,
    private val geminiApi: GeminiApi
) : PluginTextTranslator {

    override suspend fun translate(
        items: List<PluginTextTranslator.Item>,
        onProgress: (done: Int, total: Int) -> Unit
    ): Map<String, PluginTextTranslator.Result> {
        if (items.isEmpty()) return emptyMap()

        val config = resolveConfig() ?: run {
            FileLogger.w(TAG, "没有可用的模型，跳过翻译")
            return emptyMap()
        }
        val provider = buildProvider(config)

        val out = ConcurrentHashMap<String, PluginTextTranslator.Result>()
        val semaphore = Semaphore(MAX_CONCURRENCY)
        val counter = AtomicInteger(0)
        onProgress(0, items.size)

        // 失败条目直接跳过，保留原文。全部跑完再合并，保证 UI 回填时数据完整。
        coroutineScope {
            items.forEach { item ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val translated = runCatching { translateOne(provider, item) }
                            .onFailure { e ->
                                if (e is CancellationException) throw e
                                FileLogger.w(TAG, "翻译失败 ${item.id}", e)
                            }
                            .getOrNull()
                        if (translated != null) out[item.id] = translated
                        onProgress(counter.incrementAndGet(), items.size)
                    }
                }
            }
        }
        return out
    }

    private suspend fun translateOne(
        provider: AIProvider,
        item: PluginTextTranslator.Item
    ): PluginTextTranslator.Result? {
        // 名称多为专有名词，翻译收益低且容易翻坏，只翻描述。
        if (item.description.isBlank()) return null
        val response = provider.complete(
            systemPrompt = SYSTEM_PROMPT,
            messages = listOf(AgentMessage.UserMessage(content = item.description)),
            tools = emptyList()
        )
        val text = response.content.trim()
        if (text.isEmpty()) return null
        return PluginTextTranslator.Result(name = "", description = text)
    }

    /** 优先用默认模型；未设置时退回第一个可用供应商。 */
    private suspend fun resolveConfig(): AIProviderConfig? {
        val defaultProviderId = defaultModelSettingsRepository.getDefaultProviderId()
        val defaultModel = defaultModelSettingsRepository.getDefaultModel()
        if (defaultProviderId.isNotBlank() && defaultModel.isNotBlank()) {
            val config = aiProviderRepository.getProviderById(defaultProviderId)
            if (config != null && config.isEnabled && config.hasUsableApiKey) {
                return config.copy(selectedModel = defaultModel)
            }
        }
        return aiProviderRepository.getAllProviders().first()
            .firstOrNull { it.isEnabled && it.hasUsableApiKey && it.effectiveModel.isNotBlank() }
    }

    private fun buildProvider(config: AIProviderConfig): AIProvider {
        val provider: AIProvider = when (config.type) {
            ProviderType.ANTHROPIC -> AnthropicAdapter(anthropicApi)
            ProviderType.GEMINI -> GeminiAdapter(geminiApi)
            else -> OpenAIAdapter(openAIApi)
        }
        provider.apiKey = config.effectiveApiKeys.firstOrNull()?.value
            ?: throw IllegalStateException("「${config.name}」未填写 API Key")
        provider.baseUrl = config.baseUrl
        provider.model = config.effectiveModel
        provider.useFullUrl = config.useFullUrl
        provider.useResponseApi = config.useResponseApi
        provider.providerId = config.id
        return provider
    }

    private companion object {
        const val TAG = "PluginTextTranslator"
        const val MAX_CONCURRENCY = 3

        val SYSTEM_PROMPT = """
            你是插件商店的翻译。把用户给出的英文插件描述翻译成简体中文。

            要求：
            - 只输出译文，不要任何前后缀、解释或引号
            - 保留原文中的专有名词、命令、包名、模型名、链接不译
            - 保持一段话，不要拆成多段，不要加标题
            - 若原文已是中文，原样返回
        """.trimIndent()
    }
}
