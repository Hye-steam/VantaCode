package com.vantacode.feature.settings.data.remote

import android.content.Context
import com.vantacode.R
import com.vantacode.core.util.toUserMessage
import com.vantacode.feature.agent.domain.provider.joinUrl
import com.vantacode.feature.settings.domain.model.ProviderType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/** 网络类失败重试前的退避时长：跨过 libcore 解析失败缓存的有效期，否则重试必然复现同一失败。 */
private const val NETWORK_RETRY_BACKOFF_MS = 3_000L

/**
 * 模型模态：聚合网关（New API / One API 等）把对话、图片、视频、语音模型混在同一个
 * `/v1/models` 列表里，但它们的请求端点不同——对话走 `/v1/chat/completions`，
 * 图片走 `/v1/images/generations`，视频走 `/v1/videos/generations`。
 * 测试连通性按模态选端点，否则图片模型会被打到 chat 端点直接 400。
 */
enum class ModelModality { CHAT, IMAGE, VIDEO, AUDIO }

/**
 * 按 `/v1/models` 的 `supported_endpoint_types`（new-api 扩展字段）判定模态；
 * 没有该字段时返回 null，交回 [inferModelModality] 按名字兜底。
 */
fun resolveModalityFromEndpointTypes(types: List<String>?): ModelModality? {
    if (types.isNullOrEmpty()) return null
    val t = types.map { it.lowercase() }
    if (t.any { it.contains("video") }) return ModelModality.VIDEO
    if (t.any { it.contains("image") }) return ModelModality.IMAGE
    return null
}

/**
 * 按模型名推断模态（名字兜底：/v1/models 没给 endpoint types 时用）。
 * 覆盖常见命名：图像（qwen-image / gpt-image / dall-e / flux / sdxl / imagen / seedream / z-image / wanx）
 * 视频（sora / veo / kling / seedance / wan2 / hailuo / vidu / runway）
 * 语音（tts / asr / audio / cosyvoice / paraformer / whisper / speech）
 */
fun inferModelModality(model: String): ModelModality {
    val n = model.trim().lowercase()
    if (n.isEmpty()) return ModelModality.CHAT
    if (containsAny(n, listOf("tts", "asr", "audio", "cosyvoice", "paraformer", "whisper", "speech"))) {
        return ModelModality.AUDIO
    }
    if (containsAny(n, listOf("sora", "veo", "kling", "seedance", "wan2", "hailuo", "vidu", "runway"))) {
        return ModelModality.VIDEO
    }
    if (containsAny(n, listOf(
            "gpt-image", "dall-e", "dalle", "flux", "sdxl", "imagen", "seedream",
            "z-image", "qwen-image", "stable-diffusion", "midjourney", "cogview", "wanx-"
        ))
    ) {
        return ModelModality.IMAGE
    }
    return ModelModality.CHAT
}

private fun containsAny(s: String, keys: List<String>): Boolean = keys.any { s.contains(it) }

/** 拉取模型列表的结果，包含解析出的模型列表及完整的调试信息。 */
data class FetchModelsResult(
    val models: List<String>,
    val debugInfo: ModelTestResult
)

/** 拉取模型异常，附带调试信息。 */
class FetchModelsException(
    override val message: String,
    val debugInfo: ModelTestResult?
) : RuntimeException(message)

/** 测试模型连通性的结果，包含完整的请求/响应调试信息。 */
data class ModelTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String,
    val requestUrl: String = "",
    val requestHeaders: Map<String, String> = emptyMap(),
    val requestBody: String = "",
    val responseCode: Int = 0,
    val responseHeaders: Map<String, String> = emptyMap(),
    val responseBody: String = "",
    val errorDetail: String = ""
)

/**
 * 直接通过 OkHttp 调用提供商的 REST 接口来拉取模型列表与测试连通性，
 * 复用全局 OkHttpClient，独立于聊天用的 Retrofit 适配器。
 */
@Singleton
class ModelApiService @Inject constructor(
    private val client: OkHttpClient,
    @param:ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }

    // —— 模型端点类型缓存 ——
    // fetchModels 解析 /v1/models 时顺带记下每个模型的 supported_endpoint_types
    // （New API 的扩展字段：["image-generation","openai"] 等），testModel 选测试端点前查它。
    // 存 SharedPreferences：重启后仍在，避免每次都得重新 fetchModels 才知道谁是图片模型。
    private val modalityPrefs by lazy {
        context.getSharedPreferences("model_endpoint_types", Context.MODE_PRIVATE)
    }

    private fun endpointTypesKey(baseUrl: String, model: String): String =
        baseUrl.trim().trimEnd('/') + "|" + model

    private fun saveEndpointTypes(baseUrl: String, map: Map<String, List<String>>) {
        if (map.isEmpty()) return
        runCatching {
            val editor = modalityPrefs.edit()
            for ((id, types) in map) {
                editor.putString(endpointTypesKey(baseUrl, id), types.joinToString(","))
            }
            editor.apply()
        }
    }

    private fun endpointTypesOf(baseUrl: String, model: String): List<String>? {
        val raw = runCatching {
            modalityPrefs.getString(endpointTypesKey(baseUrl, model), null)
        }.getOrNull() ?: return null
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
    }

    /** 拉取提供商可用模型列表（OpenAI 兼容 / Anthropic 均为 GET /v1/models，Gemini 为 GET /v1beta/models）。 */
    suspend fun fetchModels(
        baseUrl: String,
        apiKey: String,
        type: ProviderType,
        useFullUrl: Boolean = false,
        customHeaders: Map<String, String> = emptyMap()
    ): Result<FetchModelsResult> = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        var capturedUrl = ""
        var capturedHeaders: Map<String, String> = emptyMap()
        runCatching {
            if (apiKey.isBlank()) error(context.getString(R.string.provider_api_key_required))

            val modelsPath = if (type == ProviderType.GEMINI) "v1beta/models" else "v1/models"
            val url = if (useFullUrl) baseUrl else joinUrl(baseUrl, modelsPath)
            capturedUrl = url
            val request = Request.Builder()
                .url(url)
                .applyAuth(apiKey, type)
                .applyCustomHeaders(customHeaders)
                .get()
                .build()

            val reqHeadersMap = request.headers.names().associateWith { name ->
                val raw = request.header(name).orEmpty()
                if (name.equals("Authorization", ignoreCase = true) || name.equals("x-api-key", ignoreCase = true)) {
                    if (raw.length > 12) raw.take(7) + "..." + raw.takeLast(4) else "***"
                } else {
                    raw
                }
            }
            capturedHeaders = reqHeadersMap

            client.newCall(request).execute().use { response ->
                val latency = (System.nanoTime() - start) / 1_000_000
                val body = response.body?.string().orEmpty()
                val respHeadersMap = response.headers.names().associateWith { response.header(it).orEmpty() }

                if (!response.isSuccessful) {
                    val debug = ModelTestResult(
                        success = false,
                        latencyMs = latency,
                        message = "HTTP ${response.code}: ${body.take(160)}",
                        requestUrl = url,
                        requestHeaders = reqHeadersMap,
                        requestBody = "",
                        responseCode = response.code,
                        responseHeaders = respHeadersMap,
                        responseBody = body,
                        errorDetail = body
                    )
                    throw FetchModelsException("HTTP ${response.code}: ${body.take(200)}", debug)
                }

                val jsonObj = json.parseToJsonElement(body).jsonObject
                val data = if (type == ProviderType.GEMINI) {
                    jsonObj["models"]?.jsonArray
                } else {
                    jsonObj["data"]?.jsonArray
                } ?: run {
                    val debug = ModelTestResult(
                        success = false,
                        latencyMs = latency,
                        message = context.getString(R.string.provider_fetch_missing_fields),
                        requestUrl = url,
                        requestHeaders = reqHeadersMap,
                        requestBody = "",
                        responseCode = response.code,
                        responseHeaders = respHeadersMap,
                        responseBody = body,
                        errorDetail = context.getString(R.string.provider_fetch_missing_fields_detail, body)
                    )
                    throw FetchModelsException(context.getString(R.string.provider_fetch_missing_fields), debug)
                }

                val modelList = data.mapNotNull { 
                        it.jsonObject[if (type == ProviderType.GEMINI) "name" else "id"]?.jsonPrimitive?.contentOrNull 
                    }
                    .map { if (type == ProviderType.GEMINI) it.removePrefix("models/") else it }
                    .filter { it.isNotBlank() }
                    .sorted()

                // New API 在 /v1/models 每条里附带 supported_endpoint_types（如 ["image-generation","openai"]），
                // 比模型名可靠：qwen-mt-image 名字带 image 却是对话模型。记下来给 testModel 选端点用。
                val endpointTypes = data.mapNotNull { el ->
                    val obj = el.jsonObject
                    val id = obj[if (type == ProviderType.GEMINI) "name" else "id"]
                        ?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val cleanId = if (type == ProviderType.GEMINI) id.removePrefix("models/") else id
                    val types = obj["supported_endpoint_types"]?.let { e ->
                        runCatching { e.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull()
                    }.orEmpty()
                    if (types.isEmpty()) null else cleanId to types
                }.toMap()
                saveEndpointTypes(baseUrl, endpointTypes)

                val debug = ModelTestResult(
                    success = true,
                    latencyMs = latency,
                    message = context.getString(R.string.provider_fetch_success, modelList.size, latency),
                    requestUrl = url,
                    requestHeaders = reqHeadersMap,
                    requestBody = "",
                    responseCode = response.code,
                    responseHeaders = respHeadersMap,
                    responseBody = body
                )
                FetchModelsResult(modelList, debug)
            }
        }.recoverCatching { e ->
            if (e is FetchModelsException) {
                throw e
            }
            val latency = (System.nanoTime() - start) / 1_000_000
            val fallback = context.getString(R.string.settings_models_fetch_failed)
            val debug = ModelTestResult(
                success = false,
                latencyMs = latency,
                message = e.message ?: fallback,
                requestUrl = capturedUrl,
                requestHeaders = capturedHeaders,
                errorDetail = e.stackTraceToString()
            )
            throw FetchModelsException(e.message ?: fallback, debug)
        }
    }

    /** 发送一条极短请求验证 Key + 模型 + 端点是否可用，返回耗时。 */
    suspend fun testModel(
        baseUrl: String,
        apiKey: String,
        type: ProviderType,
        useFullUrl: Boolean,
        useResponseApi: Boolean,
        model: String,
        customHeaders: Map<String, String> = emptyMap()
    ): ModelTestResult {
        // 模态判定：优先用 fetchModels 记下的 supported_endpoint_types（new-api 扩展字段），
        // 没记过再按模型名兜底。对话/图片/视频的测试端点不同，判错就会 400。
        val effective = resolveModalityFromEndpointTypes(endpointTypesOf(baseUrl, model))
            ?: inferModelModality(model)
        val first = testModelAttempt(baseUrl, apiKey, type, useFullUrl, useResponseApi, model, customHeaders, effective)
        if (!first.failure.isRetryableNetworkFailure()) return first.result
        // libcore 会缓存解析失败（约 2 秒），立即重试只会命中原样失败，故先退避再试一次
        delay(NETWORK_RETRY_BACKOFF_MS)
        return testModelAttempt(baseUrl, apiKey, type, useFullUrl, useResponseApi, model, customHeaders, effective).result
    }

    private suspend fun testModelAttempt(
        baseUrl: String,
        apiKey: String,
        type: ProviderType,
        useFullUrl: Boolean,
        useResponseApi: Boolean,
        model: String,
        customHeaders: Map<String, String>,
        modality: ModelModality = ModelModality.CHAT
    ): TestAttempt = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        var capturedUrl = ""
        var capturedHeaders: Map<String, String> = emptyMap()
        var capturedBody = ""
        try {
            if (apiKey.isBlank()) error(context.getString(R.string.provider_api_key_required))

            val (url, payload) = when (type) {
                ProviderType.ANTHROPIC -> {
                    val u = if (useFullUrl) baseUrl else joinUrl(baseUrl, "v1/messages")
                    u to """{"model":${model.jsonStr()},"max_tokens":1,"messages":[{"role":"user","content":"hi"}]}"""
                }
                ProviderType.GEMINI -> {
                    // Interactions 的请求体是 `input`（step 序列或纯字符串），必须同时切到
                    // v1beta/interactions 端点；仍打到 generateContent 会被以缺 `contents` 拒绝。
                    // 图像模型（Nano Banana 系）只支持 Interactions，无论开关是否开启都强制切。
                    if (useResponseApi || model.endsWith("-image", ignoreCase = true)) {
                        val u = if (useFullUrl) baseUrl else joinUrl(baseUrl, "v1beta/interactions")
                        u to """{"model":${model.jsonStr()},"input":"hi","store":false}"""
                    } else {
                        val u = if (useFullUrl) {
                            baseUrl
                        } else {
                            val path = if (baseUrl.trimEnd('/').endsWith(model)) {
                                baseUrl.trimEnd('/') + ":generateContent"
                            } else {
                                joinUrl(baseUrl, "v1beta/models/$model:generateContent")
                            }
                            path
                        }
                        u to """{"contents":[{"role":"user","parts":[{"text":"hi"}]}]}"""
                    }
                }
                else -> {
                    // 聚合网关同一个 /v1/models 里混着对话/图片/视频/语音模型，
                    // 端点不同：图片走 /v1/images/generations，视频走 /v1/videos/generations，
                    // 其余走 chat/completions（或 Responses API）。
                    when (modality) {
                        ModelModality.IMAGE -> {
                            val u = if (useFullUrl) baseUrl else joinUrl(baseUrl, "v1/images/generations")
                            // 图片接口要 prompt；n=1 最小请求。response_format 不传：各网关默认不同，
                            // 传 b64_json 有些网关会回 400。
                            u to """{"model":${model.jsonStr()},"prompt":"hi","n":1}"""
                        }
                        ModelModality.VIDEO -> {
                            val u = if (useFullUrl) baseUrl else joinUrl(baseUrl, "v1/videos/generations")
                            u to """{"model":${model.jsonStr()},"prompt":"hi"}"""
                        }
                        ModelModality.AUDIO -> {
                            // 语音模型没有统一的最小测试端点：TTS 走 /v1/audio/speech，
                            // ASR 要上传音频文件。这里用 chat/completions 探测（多数网关会 400），
                            // 仅用于暴露端点存在与否。
                            val u = if (useFullUrl) baseUrl else joinUrl(baseUrl, "v1/chat/completions")
                            u to """{"model":${model.jsonStr()},"max_completion_tokens":1,"messages":[{"role":"user","content":"hi"}]}"""
                        }
                        else -> {
                            // Responses API 的请求体是 `input` 格式，必须同时切到 v1/responses 端点；
                            // 仍打到 chat/completions 会被服务端以「missing field `messages`」拒绝。
                            val path = if (useResponseApi) "v1/responses" else "v1/chat/completions"
                            val u = if (useFullUrl) baseUrl else joinUrl(baseUrl, path)
                            if (useResponseApi) {
                                u to """{"model":${model.jsonStr()},"input":[{"role":"user","content":"hi"}]}"""
                            } else {
                                u to """{"model":${model.jsonStr()},"max_completion_tokens":1,"messages":[{"role":"user","content":"hi"}]}"""
                            }
                        }
                    }
                }
            }

            val request = Request.Builder()
                .url(url)
                .applyAuth(apiKey, type)
                .applyCustomHeaders(customHeaders)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            capturedUrl = url
            capturedBody = payload

            val reqHeadersMap = request.headers.names().associateWith { name ->
                val raw = request.header(name).orEmpty()
                if (name.equals("Authorization", ignoreCase = true) || name.equals("x-api-key", ignoreCase = true)) {
                    if (raw.length > 12) raw.take(7) + "..." + raw.takeLast(4) else "***"
                } else {
                    raw
                }
            }
            capturedHeaders = reqHeadersMap

            client.newCall(request).execute().use { response ->
                val latency = (System.nanoTime() - start) / 1_000_000
                val body = response.body?.string().orEmpty()
                val respHeadersMap = response.headers.names().associateWith { response.header(it).orEmpty() }

                if (response.isSuccessful) {
                    TestAttempt(ModelTestResult(
                        success = true,
                        latencyMs = latency,
                        message = context.getString(R.string.provider_test_success, latency),
                        requestUrl = url,
                        requestHeaders = reqHeadersMap,
                        requestBody = payload,
                        responseCode = response.code,
                        responseHeaders = respHeadersMap,
                        responseBody = body
                    ))
                } else {
                    TestAttempt(ModelTestResult(
                        success = false,
                        latencyMs = latency,
                        message = "HTTP ${response.code}: ${body.take(160)}",
                        requestUrl = url,
                        requestHeaders = reqHeadersMap,
                        requestBody = payload,
                        responseCode = response.code,
                        responseHeaders = respHeadersMap,
                        responseBody = body,
                        errorDetail = body
                    ))
                }
            }
        } catch (e: Exception) {
            val latency = (System.nanoTime() - start) / 1_000_000
            TestAttempt(
                result = ModelTestResult(
                    success = false,
                    latencyMs = latency,
                    message = e.toUserMessage(context),
                    requestUrl = capturedUrl,
                    requestHeaders = capturedHeaders,
                    requestBody = capturedBody,
                    errorDetail = e.stackTraceToString()
                ),
                failure = e
            )
        }
    }

    private fun Throwable?.isRetryableNetworkFailure(): Boolean =
        this is java.net.UnknownHostException ||
            this is java.net.ConnectException ||
            this is java.net.SocketTimeoutException

    private data class TestAttempt(val result: ModelTestResult, val failure: Throwable? = null)

    private fun Request.Builder.applyAuth(apiKey: String, type: ProviderType): Request.Builder =
        when (type) {
            ProviderType.ANTHROPIC -> this
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
            ProviderType.GEMINI -> this
                .header("x-goog-api-key", apiKey)
            else -> this.header("Authorization", "Bearer $apiKey")
        }

    private fun Request.Builder.applyCustomHeaders(customHeaders: Map<String, String>): Request.Builder =
        this.apply { customHeaders.forEach { (name, value) -> if (name.isNotBlank()) header(name, value) } }

    /** 转成安全的 JSON 字符串字面量（含引号、正确转义）。 */
    private fun String.jsonStr(): String = JsonPrimitive(this).toString()
}
