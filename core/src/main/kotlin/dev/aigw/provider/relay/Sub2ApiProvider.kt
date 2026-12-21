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

/**
 * sub2api 系公益站的公共实现。
 *
 * 这类站点只开 `/v1/responses`，`/v1/chat/completions` 会回
 * chat_completions_disabled；客户端还有白名单，裸 UA 回 403 client_not_allowed。
 * 所以 chat() 先把 chat 请求体转成 Responses 形态（[ResponsesWire]），
 * 带 codex_cli_rs 的 UA + originator 打过去，再把回程 SSE 翻回 chat.completion 帧。
 *
 * 差异（有无余额接口、端点列表）由子类通过构造参数给出。
 */
abstract class Sub2ApiProvider(
    override val id: String,
    override val displayName: String,
    private val host: String,
    private val defaultModels: List<String>,
    /** 上游请求是否强制 stream=true；贾维斯 / KEY RUO / OpenMinds 必须流式。 */
    private val forceStream: Boolean = true,
    /** 有 /v1/usage（balance / remaining，单位 USD）时为 true。 */
    private val hasUsage: Boolean = false,
) : Provider, CredentialImportSupport, AccountActivitySupport {

    override fun listModels(account: ProviderAccount): Result<List<String>> {
        val key = apiKeyOf(account) ?: return Result.failure(Exception("缺少 API Key"))
        val r = Http.get("$host/v1/models", authHeaders(key), timeoutMs = 20_000)
        if (!r.ok) return Result.success(defaultModels)
        val out = runCatching {
            JsonParser.parseString(r.body).asJsonObject
                .getAsJsonArray("data")
                ?.mapNotNull { it.asJsonObject.get("id")?.takeIf { p -> p.isJsonPrimitive }?.asString }
                ?.filter { it.isNotBlank() }
                .orEmpty()
        }.getOrDefault(emptyList())
        return Result.success(out.ifEmpty { defaultModels })
    }

    override fun chat(account: ProviderAccount, request: ChatRequest, sink: SseSink?): ChatResult {
        val key = apiKeyOf(account) ?: return ChatResult.Failure(
            ApiError(ApiError.Kind.AUTH, 401, "缺少 $displayName 的 API Key"),
        )
        val model = request.model.substringAfter('/', request.model).ifEmpty { defaultModels.first() }
        val payload = ResponsesWire.toResponsesBody(request.body, model, forceStream = forceStream)
        val headers = authHeaders(key) + mapOf("Accept" to "text/event-stream")

        val r = try {
            Http.postStreamCollect(
                url = "$host/v1/responses",
                headers = headers,
                json = payload.toString(),
                timeoutMs = 300_000,
            )
        } catch (e: Exception) {
            return ChatResult.Failure(ApiError(ApiError.Kind.NETWORK, 0, "连接失败：${e.message}"))
        }
        if (!r.ok) {
            val kind = when {
                r.status == 401 || r.status == 403 -> ApiError.Kind.AUTH
                r.status in 400..499 -> ApiError.Kind.CLIENT
                else -> ApiError.Kind.UPSTREAM
            }
            Log.warn("$displayName 上游 ${r.status}：${r.body.take(200)}")
            return ChatResult.Failure(ApiError(kind, r.status, r.body.take(300)))
        }

        val parsed = ResponsesWire.parseSse(r.body)
        val responseId = parsed.responseId.ifEmpty {
            "chatcmpl-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)
        }
        val created = parsed.created.takeIf { it > 0 } ?: System.currentTimeMillis() / 1000
        if (parsed.content.isBlank() && parsed.reasoning.isBlank() && parsed.toolCalls.isEmpty()) {
            return ChatResult.Failure(
                ApiError(
                    ApiError.Kind.UPSTREAM,
                    502,
                    "$displayName 没有返回内容" + if (parsed.error.isNotEmpty()) "：${parsed.error}" else "",
                ),
            )
        }

        if (request.stream && sink != null) {
            val frames = ResponsesWire.toChunkFrames(parsed, model)
            frames.forEach { sink.onData(it) }
            sink.onData("[DONE]")
            sink.onDone()
            return ChatResult.Streamed(
                events = frames.size,
                inputTokens = parsed.usage.input,
                outputTokens = parsed.usage.output,
                cachedTokens = parsed.usage.cached,
            )
        }

        // 非流式：上游只回了 SSE 文本，按解析结果拼聚合
        val json = runCatching { JsonParser.parseString(r.body).asJsonObject }.getOrNull()
        val agg = if (json != null && json.has("output")) {
            ResponsesWire.completionFromResponse(json, model)
        } else {
            ResponsesWire.completionFromParsed(parsed, model)
        }
        return ChatResult.Aggregated(agg)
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
        val r = Http.get("$host/v1/usage", authHeaders(key), timeoutMs = 20_000)
        if (!r.ok) return Result.success(BalanceInfo(remain = -1.0))
        val remain = runCatching {
            val o = JsonParser.parseString(r.body).asJsonObject
            (o.get("balance")?.takeIf { it.isJsonPrimitive }?.asDouble)
                ?: (o.get("remaining")?.takeIf { it.isJsonPrimitive }?.asDouble)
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
        "User-Agent" to ResponsesWire.CLIENT_UA,
        "originator" to ResponsesWire.CLIENT_ORIGINATOR,
    )
}
