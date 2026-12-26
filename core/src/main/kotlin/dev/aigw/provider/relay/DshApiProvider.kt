package dev.aigw.provider.relay

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.provider.AccountActivitySupport
import dev.aigw.provider.ApiError
import dev.aigw.provider.BalanceInfo
import dev.aigw.provider.ChatRequest
import dev.aigw.provider.ChatResult
import dev.aigw.provider.CheckinResult
import dev.aigw.provider.CredentialImportSupport
import dev.aigw.provider.Provider
import dev.aigw.provider.ProviderAccount
import dev.aigw.provider.SseSink
import dev.aigw.util.Http
import dev.aigw.util.Log

/**
 * DSH API（dshapi.icu）中转站。
 *
 * 与其他 sub2api 站不同，它没有客户端白名单，`/v1/chat/completions` 与
 * `/v1/responses` 都能直接调，所以按插件端实现走 chat/completions 直通。
 * 默认域名 api.dshapi.icu 在国内会被 DNS 污染，维护 HTTPS 端点并自动切换：
 * 连接失败与 5xx 换下一个，4xx 直接返回，成功端点优先用于后续请求。
 */
class DshApiProvider : Provider, CredentialImportSupport, AccountActivitySupport {

    override val id = ID
    override val displayName = "DSH API"

    private val endpointLock = Any()
    private var preferredEndpoint: String? = null
    private val deadUntil = mutableMapOf<String, Long>()
    private val endpoints = listOf(
        "https://dshapi.pw",
        "https://api1.dshapi.icu",
        "https://api2.dshapi.icu",
        "https://api3.dshapi.icu",
        "https://api4.dshapi.icu",
        "https://api5.dshapi.icu",
        "https://api6.dshapi.icu",
        "https://api.dshapi.icu",
    )
    private val defaultModels = listOf("deepseek-v4.1-flash")

    companion object {
        const val ID = "dshapi"
        private const val MODELS_PATH = "/v1/models"
        private const val USAGE_PATH = "/v1/usage"
        private const val CHAT_PATH = "/v1/chat/completions"
        private const val DEAD_MS = 60_000L
        private const val TIMEOUT_MS = 300_000
    }

    override fun listModels(account: ProviderAccount): Result<List<String>> {
        val key = apiKeyOf(account) ?: return Result.success(defaultModels)
        for (endpoint in orderedEndpoints()) {
            val result = runCatching {
                Http.get("$endpoint$MODELS_PATH", authHeaders(key), timeoutMs = 20_000)
            }.getOrNull()
            if (result == null || result.status >= 500 || result.status == 0) {
                markDead(endpoint)
                continue
            }
            if (result.status == 401 || result.status == 403) return Result.success(defaultModels)
            if (!result.ok) return Result.success(defaultModels)
            markOk(endpoint)
            val models = runCatching {
                val root = JsonParser.parseString(result.body)
                val array = if (root.isJsonObject) root.asJsonObject.get("data") else root
                array?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { item ->
                    when {
                        item.isJsonPrimitive -> item.asString.takeIf { it.isNotBlank() }
                        item.isJsonObject -> item.asJsonObject.get("id")
                            ?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                        else -> null
                    }
                }.orEmpty()
            }.getOrDefault(emptyList())
            return Result.success(models.ifEmpty { defaultModels })
        }
        return Result.success(defaultModels)
    }

    override fun chat(account: ProviderAccount, request: ChatRequest, sink: SseSink?): ChatResult {
        val key = apiKeyOf(account) ?: return ChatResult.Failure(
            ApiError(ApiError.Kind.AUTH, 401, "缺少 DSH API Key"),
        )
        val streaming = request.stream && sink != null
        val model = request.model.removePrefix("$ID/").ifEmpty { defaultModels.first() }
        val body = JsonObject().apply {
            request.body.entrySet().forEach { (name, value) -> if (name != "model") add(name, value) }
            addProperty("model", model)
            addProperty("stream", streaming)
        }
        var lastError: ApiError? = null

        for (endpoint in orderedEndpoints()) {
            if (streaming) {
                var delivered = false
                var events = 0
                val response = runCatching {
                    Http.postStream(
                        url = "$endpoint$CHAT_PATH",
                        headers = authHeaders(key) + ("Accept" to "text/event-stream"),
                        json = body.toString(),
                        timeoutMs = TIMEOUT_MS,
                        onLine = { line ->
                            when {
                                line.startsWith("data:") -> {
                                    val data = line.removePrefix("data:").trim()
                                    if (data.isEmpty()) true
                                    else {
                                        sink.onData(data)
                                        if (data != "[DONE]") {
                                            delivered = true
                                            events++
                                        }
                                        data != "[DONE]"
                                    }
                                }
                                line.startsWith(":") -> true
                                else -> true
                            }
                        },
                        onDone = {},
                    )
                }.getOrNull()

                if (response == null) {
                    markDead(endpoint)
                    lastError = ApiError(ApiError.Kind.NETWORK, 0, "DSH API 连接失败：$endpoint")
                    if (delivered) return ChatResult.Failure(lastError)
                    continue
                }
                if (response.ok) {
                    sink.onDone()
                    markOk(endpoint)
                    return ChatResult.Streamed(events = events)
                }
                lastError = errorOf(response.status, response.body)
                if (response.status >= 500 || response.status == 0) {
                    markDead(endpoint)
                    if (delivered) return ChatResult.Failure(lastError)
                    continue
                }
                return ChatResult.Failure(lastError)
            }

            val response = runCatching {
                Http.postJson(
                    url = "$endpoint$CHAT_PATH",
                    headers = authHeaders(key),
                    json = body.toString(),
                    timeoutMs = TIMEOUT_MS,
                )
            }.getOrNull()
            if (response == null) {
                markDead(endpoint)
                lastError = ApiError(ApiError.Kind.NETWORK, 0, "DSH API 连接失败：$endpoint")
                continue
            }
            if (response.ok) {
                markOk(endpoint)
                val json = runCatching { JsonParser.parseString(response.body).asJsonObject }.getOrNull()
                    ?: return ChatResult.Failure(ApiError(ApiError.Kind.UPSTREAM, 502, "DSH API 返回非 JSON"))
                return ChatResult.Aggregated(json)
            }
            lastError = errorOf(response.status, response.body)
            if (response.status >= 500 || response.status == 0) {
                markDead(endpoint)
                continue
            }
            return ChatResult.Failure(lastError)
        }

        val error = lastError ?: ApiError(ApiError.Kind.NETWORK, 0, "DSH API 的 ${endpoints.size} 个端点都未连接成功")
        Log.warn("DSH API 端点切换耗尽：${error.message}")
        return ChatResult.Failure(error)
    }

    override fun importCredentials(raw: String): ProviderAccount {
        val key = raw.trim().let { value ->
            if (!value.startsWith("{")) value
            else runCatching {
                val obj = JsonParser.parseString(value).asJsonObject
                listOf("apiKey", "api_key", "key", "token")
                    .firstNotNullOfOrNull { name ->
                        obj.get(name)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                    }.orEmpty()
            }.getOrDefault("")
        }
        require(key.isNotBlank()) { "API Key 为空" }
        return ProviderAccount(
            providerId = ID,
            uid = key.takeLast(8),
            displayName = "DSH API " + key.takeLast(6),
            apiKey = key,
        )
    }

    override fun checkin(account: ProviderAccount): Result<CheckinResult> =
        Result.success(CheckinResult.Skipped)

    override fun balance(account: ProviderAccount): Result<BalanceInfo> {
        val key = apiKeyOf(account) ?: return Result.success(BalanceInfo(remain = -1.0))
        for (endpoint in orderedEndpoints()) {
            val response = runCatching {
                Http.get("$endpoint$USAGE_PATH", authHeaders(key), timeoutMs = 20_000)
            }.getOrNull()
            if (response == null || response.status >= 500 || response.status == 0) {
                markDead(endpoint)
                continue
            }
            if (response.status == 401 || response.status == 403) {
                return Result.success(BalanceInfo(remain = -1.0))
            }
            if (!response.ok) return Result.success(BalanceInfo(-1.0, unit = "USD"))
            markOk(endpoint)
            val remain = runCatching {
                val obj = JsonParser.parseString(response.body).asJsonObject
                obj.get("remaining")?.takeIf { it.isJsonPrimitive }?.asDouble
                    ?: obj.get("balance")?.takeIf { it.isJsonPrimitive }?.asDouble
            }.getOrNull() ?: continue
            return Result.success(BalanceInfo(remain = remain, unit = "USD"))
        }
        return Result.success(BalanceInfo(remain = -1.0))
    }

    private fun orderedEndpoints(): List<String> = synchronized(endpointLock) {
        val now = System.currentTimeMillis()
        val available = endpoints.filter { (deadUntil[it] ?: 0L) <= now }.toMutableList()
        val cooling = endpoints.filter { (deadUntil[it] ?: 0L) > now }
        preferredEndpoint?.takeIf { it in available }?.let { preferred ->
            available.remove(preferred)
            available.add(0, preferred)
        }
        available + cooling
    }

    private fun markOk(endpoint: String) = synchronized(endpointLock) {
        preferredEndpoint = endpoint
        deadUntil.remove(endpoint)
    }

    private fun markDead(endpoint: String) = synchronized(endpointLock) {
        deadUntil[endpoint] = System.currentTimeMillis() + DEAD_MS
        if (preferredEndpoint == endpoint) preferredEndpoint = null
    }

    private fun apiKeyOf(account: ProviderAccount): String? =
        account.apiKey.takeIf { it.isNotBlank() } ?: account.secret.takeIf { it.isNotBlank() }

    private fun authHeaders(key: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $key",
        "Content-Type" to "application/json",
        "Accept" to "application/json",
    )

    private fun errorOf(status: Int, body: String): ApiError {
        val kind = when {
            status == 401 || status == 403 -> ApiError.Kind.AUTH
            status in 400..499 -> ApiError.Kind.CLIENT
            else -> ApiError.Kind.UPSTREAM
        }
        return ApiError(kind, status, body.take(300).ifBlank { "DSH API HTTP $status" })
    }
}
