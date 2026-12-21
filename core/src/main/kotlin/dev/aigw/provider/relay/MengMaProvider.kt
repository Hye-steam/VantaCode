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
 * MengMa AI（mengmaai.pro）图片生成站。
 *
 * 与其他 sub2api 站不同，这里是图片生成站：
 *  - `/v1/models` 只列 gpt-image-* 模型；
 *  - `/v1/chat/completions` 是图片兼容入口，返回 Markdown 图片链接；
 *  - 无客户端白名单，裸 UA 也能 200；
 *  - 有 /v1/usage 可查余额（USD）。
 *
 * 因为它是 chat/completions 直通，不走 Responses 转换，单独实现。
 */
class MengMaProvider : Provider, CredentialImportSupport, AccountActivitySupport {

    override val id = ID
    override val displayName = "MengMa AI"

    companion object {
        const val ID = "mengma"
        private const val HOST = "https://mengmaai.pro"
        private const val CHAT_PATH = "/v1/chat/completions"
        private const val MODELS_PATH = "/v1/models"
        private const val USAGE_PATH = "/v1/usage"

        val DEFAULT_MODELS = listOf(
            "gpt-image-2",
            "gpt-image-2.5-flare",
            "gpt-image-2.5-sunburst",
            "gpt-image-2.6-flare",
            "gpt-image-2.6-sunburst",
        )
    }

    override fun listModels(account: ProviderAccount): Result<List<String>> {
        val key = account.apiKey.ifBlank { account.secret }
        if (key.isBlank()) return Result.success(DEFAULT_MODELS)
        val r = Http.get("$HOST$MODELS_PATH", authHeaders(key), timeoutMs = 20_000)
        if (!r.ok) return Result.success(DEFAULT_MODELS)
        val out = runCatching {
            JsonParser.parseString(r.body).asJsonObject
                .getAsJsonArray("data")
                ?.mapNotNull { it.asJsonObject.get("id")?.takeIf { p -> p.isJsonPrimitive }?.asString }
                ?.filter { it.isNotBlank() }
                .orEmpty()
        }.getOrDefault(emptyList())
        return Result.success(out.ifEmpty { DEFAULT_MODELS })
    }

    override fun chat(account: ProviderAccount, request: ChatRequest, sink: SseSink?): ChatResult {
        val key = account.apiKey.ifBlank { account.secret }
        if (key.isBlank()) {
            return ChatResult.Failure(ApiError(ApiError.Kind.AUTH, 401, "缺少 MengMa AI 的 API Key"))
        }
        val model = request.model.substringAfter('/', request.model)
        val body = JsonObject().apply {
            request.body.entrySet().forEach { (k, v) -> if (k != "model") add(k, v) }
            addProperty("model", model)
            addProperty("stream", request.stream)
        }

        if (request.stream && sink != null) {
            var events = 0
            val r = runCatching {
                Http.postStream(
                    url = "$HOST$CHAT_PATH",
                    headers = authHeaders(key),
                    json = body.toString(),
                    timeoutMs = 300_000,
                    onLine = { line ->
                        val data = line.removePrefix("data:").trim()
                        if (data.isNotEmpty()) {
                            sink.onData(data)
                            events++
                        }
                        data != "[DONE]"
                    },
                    onDone = { sink.onDone() },
                )
            }.getOrElse { e ->
                return ChatResult.Failure(ApiError(ApiError.Kind.NETWORK, 0, "连接失败：${e.message}"))
            }
            if (!r.ok) {
                val kind = when {
                    r.status == 401 || r.status == 403 -> ApiError.Kind.AUTH
                    r.status in 400..499 -> ApiError.Kind.CLIENT
                    else -> ApiError.Kind.UPSTREAM
                }
                Log.warn("MengMa 上游 ${r.status}：${r.body.take(200)}")
                return ChatResult.Failure(ApiError(kind, r.status, r.body.take(300)))
            }
            return ChatResult.Streamed(events)
        }

        val r = Http.postJson("$HOST$CHAT_PATH", authHeaders(key), body.toString(), timeoutMs = 300_000)
        if (!r.ok) {
            val kind = when {
                r.status == 401 || r.status == 403 -> ApiError.Kind.AUTH
                r.status in 400..499 -> ApiError.Kind.CLIENT
                else -> ApiError.Kind.UPSTREAM
            }
            Log.warn("MengMa 上游 ${r.status}：${r.body.take(200)}")
            return ChatResult.Failure(ApiError(kind, r.status, r.body.take(300)))
        }
        val json = runCatching { JsonParser.parseString(r.body).asJsonObject }.getOrNull()
            ?: return ChatResult.Failure(ApiError(ApiError.Kind.UPSTREAM, 502, "MengMa 返回非 JSON"))
        return ChatResult.Aggregated(json)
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
            providerId = ID,
            uid = key.takeLast(8).ifEmpty { key.take(8) },
            displayName = "MengMa AI " + key.takeLast(6),
            apiKey = key,
        )
    }

    override fun checkin(account: ProviderAccount): Result<CheckinResult> =
        Result.success(CheckinResult.Skipped)

    override fun balance(account: ProviderAccount): Result<BalanceInfo> {
        val key = account.apiKey.ifBlank { account.secret }
        if (key.isBlank()) return Result.success(BalanceInfo(remain = -1.0))
        val r = Http.get("$HOST$USAGE_PATH", authHeaders(key), timeoutMs = 20_000)
        if (!r.ok) return Result.success(BalanceInfo(remain = -1.0))
        val remain = runCatching {
            val o = JsonParser.parseString(r.body).asJsonObject
            (o.get("balance")?.takeIf { it.isJsonPrimitive }?.asDouble)
                ?: (o.get("remaining")?.takeIf { it.isJsonPrimitive }?.asDouble)
        }.getOrNull() ?: return Result.success(BalanceInfo(remain = -1.0))
        return Result.success(BalanceInfo(remain = remain))
    }

    private fun authHeaders(key: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $key",
        "Content-Type" to "application/json",
        "User-Agent" to ResponsesWire.CLIENT_UA,
    )
}
