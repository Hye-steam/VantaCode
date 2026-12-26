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
import dev.aigw.util.arrayOrNull
import dev.aigw.util.boolOrNull
import dev.aigw.util.objOrNull
import dev.aigw.util.str
import java.security.MessageDigest

/** MengMa AI 图片生成与站点余额/签到接入。 */
class MengMaProvider : Provider, CredentialImportSupport, AccountActivitySupport {

    override val id = ID
    override val displayName = "MengMa AI"

    companion object {
        const val ID = "mengma"
        private const val HOST = "https://mengmaai.pro"
        const val LOGIN_CONFIRM_JS = "location.origin === 'https://mengmaai.pro' ? (localStorage.getItem('g2a_token') || '') : ''"
        const val LOGIN_URL = "$HOST/login"
        const val REGISTER_URL = "$HOST/register"
        private const val IMAGES_PATH = "/v1/images/generations"
        private const val MODELS_PATH = "/v1/models"
        private const val DASHBOARD_PATH = "/api/user/dashboard"
        private const val CHECKIN_PATH = "/api/user/checkin"

        val DEFAULT_MODELS = listOf(
            "gpt-image-2",
            "gpt-image-2.5",
            "gpt-image-2.5-flare",
            "gpt-image-2.5-sunburst",
            "gpt-image-2.6",
            "gpt-image-2.6-flare",
            "gpt-image-2.6-sunburst",
        )
    }

    fun generateImages(account: ProviderAccount, body: JsonObject): Http.Result {
        val key = apiKeyOf(account) ?: return Http.Result(401, "缺少 MengMa AI 的 API Key")
        val upstream = body.deepCopy().apply {
            addProperty("model", get("model").asString.removePrefix("$ID/"))
            remove("stream")
        }
        return Http.postJson("$HOST$IMAGES_PATH", authHeaders(key), upstream.toString(), timeoutMs = 300_000)
    }

    fun editImages(account: ProviderAccount, contentType: String, bytes: ByteArray): Http.Result {
        val key = apiKeyOf(account) ?: return Http.Result(401, "缺少 MengMa AI 的 API Key")
        val headers = authHeaders(key) + ("Content-Type" to contentType)
        return Http.postBytes("$HOST/v1/images/edits", headers, bytes, 300_000)
    }

    internal fun verifyKey(account: ProviderAccount): Result<List<String>> = runCatching {
        val key = apiKeyOf(account) ?: error("缺少 API Key")
        val r = Http.get("$HOST$MODELS_PATH", authHeaders(key), 20_000)
        check(r.ok) { "$displayName 模型查询失败（HTTP ${r.status}）" }
        relayModels(DEFAULT_MODELS) { r }
    }

    override fun listModels(account: ProviderAccount): Result<List<String>> {
        if (apiKeyOf(account) == null) return Result.success(emptyList())
        return verifyKey(account).recover { DEFAULT_MODELS }
    }

    override fun chat(account: ProviderAccount, request: ChatRequest, sink: SseSink?): ChatResult {
        val model = request.model.removePrefix("$ID/")
        val messages = request.body.arrayOrNull("messages")?.filter { it.isJsonObject }?.map { it.asJsonObject }.orEmpty()
        val prompt = ResponsesWire.textOf(messages.lastOrNull { it.str("role") == "user" }?.get("content"))
        if (prompt.isBlank()) return ChatResult.Failure(ApiError(ApiError.Kind.CLIENT, 400, "messages 里没有可用文本"))
        fun reply(text: String): ChatResult {
            val parsed = ResponsesWire.Parsed(text, "", emptyList(), "", ResponsesWire.Usage())
            if (!request.stream || sink == null) return ChatResult.Aggregated(ResponsesWire.completionFromParsed(parsed, model))
            val frames = ResponsesWire.toChunkFrames(parsed, model)
            frames.forEach { sink.onData(it) }
            sink.onData("[DONE]")
            sink.onDone()
            return ChatResult.Streamed(frames.size)
        }
        if (messages.any { msg ->
            val text = ResponsesWire.textOf(msg.get("content")).lowercase()
            msg.str("role") in listOf("system", "developer") && ("title generator" in text || "conversation title" in text)
        }) return reply(prompt.take(24))
        val payload = JsonObject().apply {
            addProperty("model", model)
            addProperty("prompt", prompt)
            addProperty("n", 1)
            addProperty("size", request.body.str("size").ifBlank { "1024x1024" })
            addProperty("response_format", "url")
            request.body.get("quality")?.let { add("quality", it) }
        }
        val r = try {
            generateImages(account, payload)
        } catch (e: Exception) {
            return ChatResult.Failure(Http.networkError(e))
        }
        if (!r.ok) {
            val kind = when (r.status) {
                401 -> ApiError.Kind.AUTH
                in 400..499 -> ApiError.Kind.CLIENT
                else -> ApiError.Kind.UPSTREAM
            }
            return ChatResult.Failure(ApiError(kind, r.status, r.body.take(300)))
        }
        val json = runCatching { JsonParser.parseString(r.body).asJsonObject }.getOrNull()
        val text = json?.let { markdown(it, model) }
            ?: return ChatResult.Failure(ApiError(ApiError.Kind.UPSTREAM, 502, "MengMa AI 未返回图片"))
        return reply(text)
    }

    internal fun markdown(json: JsonObject, model: String): String? {
        val images = json.arrayOrNull("data")?.mapNotNull { item ->
            val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            obj.str("url").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: obj.str("b64_json").takeIf { it.isNotBlank() }?.let { "data:image/png;base64,$it" }
        }.orEmpty()
        if (images.isEmpty()) return null
        return buildString {
            appendLine("已生成 ${images.size} 张图（$model）：")
            images.forEach { appendLine(); appendLine("![图片]($it)") }
            val usage = json.objOrNull("usage") ?: return@buildString
            val cost = usage.str("cost").toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@buildString
            val ms = usage.str("duration_ms").toLongOrNull()
            append("\n> 本次花费 $cost ${usage.str("cost_unit", "CNY")}")
            if (ms != null) append("，耗时 ${Math.round(ms / 1000.0)} 秒")
        }
    }

    override fun importCredentials(raw: String): ProviderAccount {
        val value = raw.trim()
        val obj = if (value.startsWith("{")) runCatching { JsonParser.parseString(value).asJsonObject }
            .getOrNull() ?: error("凭证 JSON 格式错误") else null
        val key = if (obj == null) value else listOf("apiKey", "api_key", "key", "token")
            .firstNotNullOfOrNull { obj.str(it).trim().takeIf(String::isNotBlank) }.orEmpty()
        require(key.isNotBlank() && key.none { it.isWhitespace() || it.isISOControl() }) { "请输入有效的 API Key" }
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        return ProviderAccount(ID, digest, "MengMa AI ${digest.take(6)}", apiKey = key)
    }

    internal fun bindLogin(account: ProviderAccount, token: String): Pair<ProviderAccount, BalanceInfo> {
        val key = apiKeyOf(account) ?: error("请先添加 API Key")
        require(token.isNotBlank() && token.none { it.isWhitespace() || it.isISOControl() }) { "请在站点完成登录" }
        val secret = JsonObject().apply { addProperty("sessionToken", token) }
        val merged = account.copy(apiKey = key, secret = secret.toString())
        return merged to balance(merged).getOrThrow()
    }

    internal fun hasSession(account: ProviderAccount) = sessionTokenOf(account) != null

    override fun checkin(account: ProviderAccount): Result<CheckinResult> = runCatching {
        val token = sessionTokenOf(account) ?: error("请先在此账号下网页登录 MengMa AI")
        val headers = authHeaders(token)
        val url = "$HOST$CHECKIN_PATH"
        checkinSite(Http.get(url, headers, 20_000)) { Http.postJson(url, headers, "{}", 20_000) }
    }

    internal fun checkinSite(status: Http.Result, claim: () -> Http.Result): CheckinResult {
        val state = siteData(status)
        if (state.boolOrNull("enabled") == false) return CheckinResult.Skipped
        if (state.boolOrNull("checked_today") == true) {
            val reward = state.str("today_reward").toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
            return CheckinResult.Done(if (reward == null) "今日已签到" else "今日已签到（+¥%.2f）".format(reward))
        }
        val result = claim()
        if (result.status == 409) return CheckinResult.Done("今日已签到")
        val reward = siteData(result).str("reward").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
            ?: error("签到响应未返回奖励，请刷新状态")
        return CheckinResult.Done(if (reward > 0) "签到成功，到账 ¥%.2f".format(reward) else "签到成功（空奖）")
    }

    internal fun siteData(result: Http.Result): JsonObject {
        if (result.status == 401 || result.status == 403) error("MengMa 登录已过期，请重新登录")
        check(result.ok) { "MengMa 站点请求失败（HTTP ${result.status}）" }
        val root = runCatching { JsonParser.parseString(result.body).asJsonObject }.getOrNull()
            ?: error("MengMa 站点返回格式异常")
        check(!root.has("error") || root.get("error").isJsonNull) { "MengMa 站点请求未成功" }
        return root.objOrNull("data") ?: root
    }

    override fun balance(account: ProviderAccount): Result<BalanceInfo> = runCatching {
        val token = sessionTokenOf(account) ?: error("余额需登录 MengMa AI 站点查询")
        val root = siteData(Http.get("$HOST$DASHBOARD_PATH", authHeaders(token), 20_000))
        val remain = (root.objOrNull("user") ?: root).str("balance").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
            ?: error("MengMa 未返回有效余额")
        BalanceInfo(remain = remain, unit = "CNY")
    }

    private fun sessionTokenOf(account: ProviderAccount): String? = runCatching {
        JsonParser.parseString(account.secret).asJsonObject.str("sessionToken").takeIf(String::isNotBlank)
    }.getOrNull()

    private fun apiKeyOf(account: ProviderAccount): String? =
        account.apiKey.takeIf { it.isNotBlank() } ?: account.secret.takeIf { it.isNotBlank() && !it.startsWith("{") }

    private fun authHeaders(key: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $key",
        "Content-Type" to "application/json",
        "Accept" to "application/json",
    )
}
