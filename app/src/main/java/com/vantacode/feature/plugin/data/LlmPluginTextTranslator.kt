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
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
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
import kotlinx.coroutines.delay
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
 * 多个描述合并成一次请求：商店里几十个插件逐个翻就是几十次模型调用，
 * 按 BATCH_SIZE 合并后调用数降到约 1/5。合并后单批失败只影响这一批，
 * 其余批次照常返回。
 *
 * 翻译结果会持久缓存：以描述文本的 SHA-256 为 key，存在应用 cacheDir 下的
 * `plugin_translations.json` 里（上限 500 条，超了按写入顺序淘汰最旧的）。
 * 插件描述没变就直接命中缓存，不再发请求、不再计费；描述改了则 key 变了，
 * 自动重新翻译。cacheDir 可能被系统在存储紧张时清理，丢了也只是重翻一次，
 * 不写回插件索引，不影响商店数据。
 */
@Singleton
class LlmPluginTextTranslator @Inject constructor(
    @ApplicationContext private val context: Context,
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

        // 先查持久缓存：命中就不发请求。key 是描述文本的 SHA-256，与插件 id 无关，
        // 同一段描述在多个插件里出现也只翻一次；描述改了 key 就变了，自动重翻。
        loadCache()
        val toTranslate = mutableListOf<PluginTextTranslator.Item>()
        items.forEach { item ->
            val cached = synchronized(cacheLock) { cache[keyFor(item.description)] }
            if (cached != null) {
                out[item.id] = PluginTextTranslator.Result(name = "", description = cached)
                onProgress(counter.incrementAndGet(), items.size)
            } else {
                toTranslate.add(item)
            }
        }

        val batches = toTranslate.chunked(BATCH_SIZE)

        // 失败条目直接跳过，保留原文。全部跑完再合并，保证 UI 回填时数据完整。
        coroutineScope {
            batches.forEach { batch ->
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val translated = translateBatchWithRetry(provider, batch)
                        if (translated.isNotEmpty()) {
                            out.putAll(translated)
                            translated.forEach { (id, result) ->
                                batch.firstOrNull { it.id == id }
                                    ?.let { putCache(it.description, result.description) }
                            }
                        }
                        onProgress(counter.addAndGet(batch.size), items.size)
                    }
                }
            }
        }
        if (toTranslate.isNotEmpty()) saveCache()
        return out
    }

    /**
     * 一批翻译失败时重试一次。
     *
     * 几十个插件里偶尔撞上一次 429 或超时是常事，不重试就等于永久丢一条，
     * 用户看到的是「有些描述没翻」，也没有任何提示。退避时间取短值，
     * 商店翻译是用户主动点的，等太久不如让他重来。
     */
    private suspend fun translateBatchWithRetry(
        provider: AIProvider,
        batch: List<PluginTextTranslator.Item>
    ): Map<String, PluginTextTranslator.Result> {
        val first = runCatching { translateBatch(provider, batch) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (!first.isNullOrEmpty() && first.size == batch.size) return first

        // 首次有部分失败时，只对还缺的那几条重试，已成功的不再请求
        val missing = batch.filter { first?.containsKey(it.id) != true }
        if (missing.isEmpty()) return first.orEmpty()

        delay(RETRY_DELAY_MS)
        val second = runCatching { translateBatch(provider, missing) }
            .onFailure { e ->
                if (e is CancellationException) throw e
                FileLogger.w(TAG, "翻译重试仍失败（${missing.size} 条）", e)
            }
            .getOrNull()

        return first.orEmpty() + second.orEmpty()
    }

    /**
     * 把一批描述合并成一次请求。
     *
     * 用编号分隔，要求模型按同样的编号回填。模型偶尔会多写或漏写编号，
     * 所以解析时按编号严格匹配，对不上的条目当作没翻到，交给重试或保留原文。
     */
    private suspend fun translateBatch(
        provider: AIProvider,
        batch: List<PluginTextTranslator.Item>
    ): Map<String, PluginTextTranslator.Result> {
        val candidates = batch.filter { it.description.isNotBlank() }
        if (candidates.isEmpty()) return emptyMap()

        if (candidates.size == 1) {
            val only = candidates.first()
            val text = requestTranslation(provider, only.description)
            return if (text.isNullOrBlank()) emptyMap()
            else mapOf(only.id to PluginTextTranslator.Result(name = "", description = text))
        }

        val payload = buildString {
            candidates.forEachIndexed { index, item ->
                append("【").append(index + 1).append("】")
                // 描述里本身可能带换行，压成单行避免和编号分隔冲突
                append(item.description.replace(Regex("\\s+"), " ").trim())
                append('\n')
            }
        }
        val response = requestTranslation(provider, payload) ?: return emptyMap()

        val out = mutableMapOf<String, PluginTextTranslator.Result>()
        for ((index, item) in candidates.withIndex()) {
            val mark = index + 1
            // 截取从【n】到下一个【m】之间，最后一条取到结尾
            val start = response.indexOf("【$mark】")
            if (start < 0) continue
            val bodyStart = start + "【$mark】".length
            val next = response.indexOf("【${mark + 1}】")
            val body = response.substring(
                bodyStart,
                if (next > bodyStart) next else response.length
            ).trim()
            if (body.isEmpty()) continue
            out[item.id] = PluginTextTranslator.Result(name = "", description = body)
        }
        return out
    }

    private suspend fun requestTranslation(provider: AIProvider, text: String): String? {
        val response = provider.complete(
            systemPrompt = SYSTEM_PROMPT,
            messages = listOf(AgentMessage.UserMessage(content = text)),
            tools = emptyList()
        )
        return response.content.trim().takeIf { it.isNotEmpty() }
    }

    // ---- 持久翻译缓存（cacheDir/plugin_translations.json，key = 描述 SHA-256） ----

    private val cache = LinkedHashMap<String, String>()
    private val cacheLock = Any()
    @Volatile
    private var cacheLoaded = false

    private fun cacheFile(): File = File(context.cacheDir, CACHE_FILE_NAME)

    private fun keyFor(description: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(description.trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun loadCache() {
        if (cacheLoaded) return
        synchronized(cacheLock) {
            if (cacheLoaded) return
            cacheLoaded = true
            runCatching {
                val file = cacheFile()
                if (!file.isFile) return@runCatching
                val json = JSONObject(file.readText())
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    cache[key] = json.optString(key)
                }
                while (cache.size > MAX_CACHE_ENTRIES) {
                    cache.entries.iterator().let { it.next(); it.remove() }
                }
            }.onFailure { e -> FileLogger.w(TAG, "翻译缓存读取失败，忽略", e) }
        }
    }

    private fun putCache(description: String, translated: String) {
        synchronized(cacheLock) {
            cache[keyFor(description)] = translated
            while (cache.size > MAX_CACHE_ENTRIES) {
                cache.entries.iterator().let { it.next(); it.remove() }
            }
        }
    }

    private fun saveCache() {
        synchronized(cacheLock) {
            runCatching {
                val json = JSONObject()
                cache.forEach { (key, value) -> json.put(key, value) }
                val file = cacheFile()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(json.toString())
                if (!tmp.renameTo(file)) file.writeText(json.toString())
            }.onFailure { e -> FileLogger.w(TAG, "翻译缓存写入失败，忽略", e) }
        }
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

        /** 同时在飞的批次数。压到 3 避免撞上游速率限制。 */
        const val MAX_CONCURRENCY = 3

        /** 每批合并多少个描述；越大调用次数越少，但单批出错影响面也越大。 */
        const val BATCH_SIZE = 5

        const val RETRY_DELAY_MS = 1200L

        const val CACHE_FILE_NAME = "plugin_translations.json"
        const val MAX_CACHE_ENTRIES = 500

        val SYSTEM_PROMPT = """
            你是插件商店的翻译。把用户给出的每条英文插件描述翻译成简体中文。

            输入格式：每条以【1】【2】这样的编号开头，可能有多条。
            输出要求：
            - 严格按同样的编号逐条输出，格式为【1】译文，不要合并、不要漏条、不要多写编号
            - 只输出译文，不要任何前后缀、解释或引号
            - 保留原文中的专有名词、命令、包名、模型名、链接不译
            - 每条译文保持一段话，不要拆成多段，不要加标题
            - 若某条原文已是中文，该条原样返回
        """.trimIndent()
    }
}
