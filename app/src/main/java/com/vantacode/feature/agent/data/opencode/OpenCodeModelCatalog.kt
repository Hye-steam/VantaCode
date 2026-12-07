package com.vantacode.feature.agent.data.opencode

import com.vantacode.core.util.FileLogger
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * 从本机网关拉取模型，并只保留免费、可对话的那些。
 *
 * 过滤规则与原插件（jieapi.opencode-free）保持一致：
 *  - 免费：id 为 big-pickle，或以 -free 结尾
 *  - 排除只支持 responses 协议的几个（上游对 chat/completions 不认）
 */
@Singleton
class OpenCodeModelCatalog @Inject constructor(
    private val client: OkHttpClient
) {
    private companion object {
        const val TAG = "OpenCodeModelCatalog"

        /** 上游不供应 chat/completions 的免费模型，调用必然失败。 */
        val RESPONSES_ONLY = setOf(
            "hy4-flash-free",
            "seaglass-alpha-free",
            "iceman-free",
            "flint-40b-free",
            "jev-1.13-free"
        )

        fun isFreeModel(id: String): Boolean =
            id == "big-pickle" || id.endsWith("-free", ignoreCase = true)

        fun isUsableFreeModel(id: String): Boolean =
            isFreeModel(id) && id !in RESPONSES_ONLY
    }

    /** 拉取并过滤；失败返回空列表，由调用方决定是否保留旧值。 */
    suspend fun fetch(): List<String> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${OpenCodeGateway.BASE_URL}/models")
            .header("Authorization", "Bearer ${OpenCodeGateway.PLACEHOLDER_KEY}")
            .header("Accept", "application/json")
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    FileLogger.w(TAG, "拉模型失败 HTTP ${resp.code}")
                    return@withContext emptyList()
                }
                val body = resp.body?.string().orEmpty()
                val array = JSONObject(body).optJSONArray("data") ?: return@withContext emptyList()
                val out = mutableListOf<String>()
                for (i in 0 until array.length()) {
                    val id = array.optJSONObject(i)?.optString("id").orEmpty()
                    if (id.isNotEmpty() && isUsableFreeModel(id) && id !in out) out += id
                }
                out
            }
        } catch (e: IOException) {
            FileLogger.w(TAG, "拉模型异常", e)
            emptyList()
        } catch (e: Exception) {
            FileLogger.w(TAG, "解析模型列表失败", e)
            emptyList()
        }
    }
}
