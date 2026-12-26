package dev.aigw.provider.relay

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
import dev.aigw.util.str
import java.io.File

abstract class Sub2ApiProvider(
    override val id: String,
    override val displayName: String,
    private val host: String,
    private val defaultModels: List<String>,
    /** 上游请求是否强制 stream=true；贾维斯 / KEY RUO / OpenMinds 必须流式。 */
    private val forceStream: Boolean = true,
    /** 有 /v1/usage（balance / remaining，单位 USD）时为 true。 */
    private val hasUsage: Boolean = false,
    budgetFile: File? = null,
) : Provider, CredentialImportSupport, AccountActivitySupport {

    private val budgets = budgetFile?.let { TurnBudgets(it) }

    internal fun verifyKey(account: ProviderAccount): Result<List<String>> = runCatching {
        val key = apiKeyOf(account) ?: error("缺少 API Key")
        val r = Http.get("$host/v1/models", authHeaders(key), 20_000)
        if (id == OpenMindsProvider.ID && r.status == 403 && r.body.contains("INSUFFICIENT_BALANCE", true)) {
            return@runCatching defaultModels
        }
        check(r.ok) { "$displayName 模型查询失败（HTTP ${r.status}）" }
        relayModels(defaultModels) { r }
    }

    override fun listModels(account: ProviderAccount): Result<List<String>> {
        if (apiKeyOf(account) == null) return Result.success(emptyList())
        return verifyKey(account).recover { defaultModels }
    }

    override fun chat(account: ProviderAccount, request: ChatRequest, sink: SseSink?): ChatResult {
        val key = apiKeyOf(account) ?: return ChatResult.Failure(
            ApiError(ApiError.Kind.AUTH, 401, "缺少 $displayName 的 API Key"),
        )
        val model = request.model.removePrefix("$id/").ifEmpty { defaultModels.first() }
        val payload = ResponsesWire.toResponsesBody(request.body, model, forceStream = forceStream)
        val headers = authHeaders(key) + mapOf("Accept" to "text/event-stream")
        fun send() = Http.postStreamCollect("$host/v1/responses", headers, payload.toString())
        val r = try {
            budgets?.request(key, model, payload, ::send) ?: send()
        } catch (e: Exception) {
            return ChatResult.Failure(Http.networkError(e))
        }
        if (!r.ok) {
            if (id == OpenMindsProvider.ID && r.body.contains("INSUFFICIENT_BALANCE", true)) {
                return ChatResult.Failure(ApiError(ApiError.Kind.CLIENT, 403, "余额不足，请到 OpenMinds 网页「每日领取」获取额度"))
            }
            if (r.status == 403 && r.body.contains("client_not_allowed", true)) {
                return ChatResult.Failure(ApiError(ApiError.Kind.CLIENT, 403, "$displayName 未开放此客户端，请使用站点支持的客户端"))
            }
            val kind = when {
                r.status == 401 || r.status == 403 -> ApiError.Kind.AUTH
                r.status in 400..499 -> ApiError.Kind.CLIENT
                else -> ApiError.Kind.UPSTREAM
            }
            Log.warn("$displayName 上游 ${r.status}：${r.body.take(200)}")
            return ChatResult.Failure(ApiError(kind, r.status, r.body.take(300)))
        }

        return parseCollected(r, request, model, sink)
    }

    override fun importCredentials(raw: String): ProviderAccount {
        val key = raw.trim().let { t ->
            if (t.startsWith("{")) {
                runCatching {
                    val o = JsonParser.parseString(t).asJsonObject
                    o.get("apiKey")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: o.get("api_key")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: o.get("key")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: o.get("token")?.takeIf { it.isJsonPrimitive }?.asString
                }.getOrNull().orEmpty()
            } else {
                t
            }
        }
        require(key.isNotBlank()) { "API Key 为空" }
        return ProviderAccount(
            providerId = id,
            uid = key.takeLast(8).ifEmpty { key.take(8) },
            displayName = "$displayName " + key.takeLast(6),
            apiKey = key,
        )
    }

    override fun checkin(account: ProviderAccount): Result<CheckinResult> =
        Result.success(CheckinResult.Skipped)

    override fun balance(account: ProviderAccount): Result<BalanceInfo> {
        if (!hasUsage) return Result.success(BalanceInfo(remain = -1.0))
        val key = apiKeyOf(account) ?: return Result.success(BalanceInfo(remain = -1.0))
        val r = runCatching { Http.get("$host/v1/usage", authHeaders(key), timeoutMs = 20_000) }
            .getOrElse { return Result.failure(it) }
        if (!r.ok) return Result.success(BalanceInfo(remain = -1.0))
        val remain = runCatching {
            val o = JsonParser.parseString(r.body).asJsonObject
            (o.str("remaining").toDoubleOrNull() ?: o.str("balance").toDoubleOrNull())?.takeIf { it.isFinite() }
        }.getOrNull() ?: return Result.success(BalanceInfo(remain = -1.0))
        return Result.success(BalanceInfo(remain = remain, unit = "USD"))
    }

    /** 从 credential 里取 API Key：裸字符串、{apiKey}、{api_key}、{key} 都认。 */
    private fun apiKeyOf(account: ProviderAccount): String? {
        account.apiKey.takeIf { it.isNotBlank() }?.let { return it }
        account.secret.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    private fun authHeaders(key: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $key",
        "Content-Type" to "application/json",
        "User-Agent" to "VantaGate",
        "Accept" to "application/json",
    )

    private fun parseCollected(r: Http.Result, request: ChatRequest, model: String, sink: SseSink?): ChatResult {
        val parsed = ResponsesWire.parseSse(r.body)
        if (parsed.error.isNotEmpty() || (parsed.content.isBlank() && parsed.reasoning.isBlank() && parsed.toolCalls.isEmpty())) {
            return ChatResult.Failure(ApiError(ApiError.Kind.UPSTREAM, 502, parsed.error.ifBlank { "$displayName 没有返回内容" }))
        }
        if (request.stream && sink != null) {
            val frames = ResponsesWire.toChunkFrames(parsed, model)
            frames.forEach { sink.onData(it) }
            sink.onData("[DONE]")
            sink.onDone()
            return ChatResult.Streamed(frames.size, parsed.usage.input, parsed.usage.output, parsed.usage.cached)
        }
        return ChatResult.Aggregated(ResponsesWire.completionFromParsed(parsed, model))
    }
}

internal fun relayModels(defaults: List<String>, fetch: () -> Http.Result): List<String> = runCatching {
    val result = fetch()
    if (!result.ok) return defaults
    val root = JsonParser.parseString(result.body)
    val array = if (root.isJsonObject) root.asJsonObject.getAsJsonArray("data") else root.asJsonArray
    array.mapNotNull { element ->
        when {
            element.isJsonObject -> element.asJsonObject.str("id")
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> element.asString
            else -> null
        }?.trim()?.takeIf { it.isNotEmpty() }
    }.distinct().ifEmpty { defaults }
}.getOrDefault(defaults)
