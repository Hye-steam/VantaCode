package com.vantacode.feature.agent.domain.tool.session

import com.vantacode.feature.agent.domain.model.AgentContext
import com.vantacode.feature.agent.domain.tool.AbstractContextualTool
import com.vantacode.feature.agent.domain.tool.ParameterType
import com.vantacode.feature.agent.domain.tool.ToolCapability
import com.vantacode.feature.agent.domain.tool.ToolParameter
import com.vantacode.feature.agent.domain.tool.ToolPermissionPolicy
import com.vantacode.feature.agent.domain.tool.ToolResult
import com.vantacode.feature.agent.data.local.dao.AgentMessageDao
import com.vantacode.feature.agent.data.local.entity.AgentMessageEntity
import com.vantacode.feature.agent.data.local.dao.ChatSessionDao
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

/**
 * 读取历史会话，让 AI 能接着别人的结论继续干，或把旧会话的任务搬过来。
 *
 * 三种模式，默认 summary：
 *  - summary：只给概览（标题、消息数、用户提问、最后一条回复）。一个长会话动辄
 *    几万字符，直接全塞进上下文会把当前任务挤掉，所以先让模型看清楚再决定读细节。
 *  - recent：最近 N 轮的完整内容，用于「接着上次继续」。
 *  - search：在会话内按关键词找消息，用于「找当时的结论」。
 *
 * 只读当前工作区的会话。会话表按 workspacePath 隔离，跨项目读会把无关数据
 * 拉进上下文，也容易串出别的项目的密钥。
 *
 * 不做脱敏：调用方要的就是原文（有时就是要看当时贴的 key）。代价是这些内容
 * 会原样进模型上下文，介意的话用 excludePatterns 传正则排除。
 */
class ReadSessionTool @Inject constructor(
    private val sessionDao: ChatSessionDao,
    private val messageDao: AgentMessageDao
) : AbstractContextualTool() {

    override val name = "readSession"

    // 纯读取，不改任何东西，不必每次问用户
    override val permissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    override val capabilities = setOf(ToolCapability.READ_WORKSPACE)

    override val description =
        "读取当前工作区的历史会话内容。用于：参考旧会话的结论继续工作、把某个会话里的任务搬到当前会话执行。" +
            "默认 summary 模式先看概览；需要细节再用 recent 读最近几轮，或用 search 精确找消息。"

    override val parameters: Map<String, ToolParameter> = mapOf(
        "mode" to ToolParameter(
            name = "mode",
            type = ParameterType.STRING,
            description = "读取模式：summary（概览，默认）/ recent（最近 N 轮全文）/ search（按关键词找）",
            enum = listOf("summary", "recent", "search"),
            required = false
        ),
        "sessionId" to ToolParameter(
            name = "sessionId",
            type = ParameterType.STRING,
            description = "指定会话 id。省略则按 query 搜索会话标题",
            required = false
        ),
        "query" to ToolParameter(
            name = "query",
            type = ParameterType.STRING,
            description = "按标题关键词找会话（不区分大小写）。sessionId 与 query 至少给一个",
            required = false
        ),
        "limit" to ToolParameter(
            name = "limit",
            type = ParameterType.INTEGER,
            description = "recent 模式读最近多少条消息，默认 20，上限 100",
            required = false
        ),
        "keyword" to ToolParameter(
            name = "keyword",
            type = ParameterType.STRING,
            description = "search 模式要查找的关键词（不区分大小写）",
            required = false
        ),
        "excludePatterns" to ToolParameter(
            name = "excludePatterns",
            type = ParameterType.STRING,
            description = "可选。正则，命中的行会被替换成 [已过滤]。不传则原样返回",
            required = false
        )
    )

    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: AgentContext
    ): ToolResult {
        val mode = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            .ifBlank { "summary" }
        val sessionId = args["sessionId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val keyword = args["keyword"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val excludePattern = args["excludePatterns"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 100)

        val workspace = context.projectRoot
        if (workspace.isBlank()) {
            return ToolResult.Error("当前没有工作区，无法读取会话", "NO_WORKSPACE")
        }

        // 定位目标会话
        val target = when {
            sessionId.isNotBlank() -> {
                // 按 id 取时也要校验工作区：不能靠 id 绕过隔离
                sessionDao.getAllSessionsByWorkspaceOnce(workspace)
                    .firstOrNull { it.id == sessionId }
                    ?: return ToolResult.Error("当前工作区里没有 id 为 $sessionId 的会话", "SESSION_NOT_FOUND")
            }
            query.isNotBlank() -> {
                val all = sessionDao.getAllSessionsByWorkspaceOnce(workspace)
                val hits = all.filter { it.title.contains(query, ignoreCase = true) }
                when {
                    hits.isEmpty() -> return ToolResult.Error("没有标题包含「$query」的会话", "SESSION_NOT_FOUND")
                    hits.size > 1 -> return ToolResult.Success(
                        JsonPrimitive(
                            buildString {
                                appendLine("找到 ${hits.size} 个标题匹配「$query」的会话，请用 sessionId 指定：")
                                hits.take(10).forEach { appendLine("- ${it.id}  ${it.title}") }
                            }.trim()
                        )
                    )
                    else -> hits.first()
                }
            }
            else -> return ToolResult.Error("需要提供 sessionId 或 query", "MISSING_TARGET")
        }

        val raw = messageDao.getMessagesBySessionOnce(target.id)
        if (raw.isEmpty()) {
            return ToolResult.Success(JsonPrimitive("会话「${target.title}」还没有消息"))
        }

        // 读自己时截断到调用点之前：否则模型会读到自己刚写的内容，容易陷入复读
        val messages = if (target.id == context.sessionId) raw.dropLast(1) else raw

        val text = when (mode) {
            "recent" -> buildRecent(target.title, messages, limit)
            "search" -> {
                if (keyword.isBlank()) {
                    return ToolResult.Error("search 模式需要 keyword", "MISSING_KEYWORD")
                }
                buildSearch(target.title, messages, keyword, limit)
            }
            else -> buildSummary(target.title, messages)
        }

        return ToolResult.Success(JsonPrimitive(applyExclude(text, excludePattern)))
    }

    /** 概览：让模型快速判断这个会话跟自己要干的事有没有关系。 */
    private fun buildSummary(title: String, messages: List<AgentMessageEntity>): String {
        val userMsgs = messages.filter { it.role == "user" }
        val aiMsgs = messages.filter { it.role == "assistant" }
        return buildString {
            appendLine("会话：$title")
            appendLine("消息数：${messages.size}（用户 ${userMsgs.size} / AI ${aiMsgs.size}）")
            appendLine()
            appendLine("用户的提问：")
            userMsgs.takeLast(10).forEachIndexed { i, m ->
                val oneLine = m.content.replace(Regex("\\s+"), " ").trim().take(120)
                appendLine("${i + 1}. $oneLine")
            }
            val lastAi = aiMsgs.lastOrNull()
            if (lastAi != null) {
                appendLine()
                appendLine("最后的 AI 回复（前 800 字）：")
                appendLine(lastAi.content.take(800))
            }
        }.trim()
    }

    /** 最近 N 条全文：用于「接着上次继续」。 */
    private fun buildRecent(
        title: String,
        messages: List<AgentMessageEntity>,
        limit: Int
    ): String {
        val tail = messages.takeLast(limit)
        return buildString {
            appendLine("会话：$title（最近 ${tail.size} 条，共 ${messages.size} 条）")
            appendLine()
            tail.forEach { m ->
                val who = when (m.role) {
                    "user" -> "用户"
                    "assistant" -> "AI"
                    else -> m.role
                }
                appendLine("[$who] ${m.content}")
                appendLine()
            }
        }.trim()
    }

    /** 关键词查找：命中处前后各 200 字，避免返回整条超长消息。 */
    private fun buildSearch(
        title: String,
        messages: List<AgentMessageEntity>,
        keyword: String,
        limit: Int
    ): String {
        val hits = messages.filter { it.content.contains(keyword, ignoreCase = true) }
        if (hits.isEmpty()) return "会话「$title」里没有包含「$keyword」的消息"
        return buildString {
            appendLine("会话：$title 中匹配「$keyword」的消息（${hits.size} 条，显示前 ${minOf(hits.size, limit)} 条）")
            appendLine()
            hits.take(limit).forEach { m ->
                val who = when (m.role) {
                    "user" -> "用户"
                    "assistant" -> "AI"
                    else -> m.role
                }
                val idx = m.content.indexOf(keyword, ignoreCase = true)
                val start = (idx - 200).coerceAtLeast(0)
                val end = (idx + keyword.length + 200).coerceAtMost(m.content.length)
                val snippet = m.content.substring(start, end)
                    .replace(Regex("\\s+"), " ").trim()
                appendLine("[$who] …$snippet…")
                appendLine()
            }
        }.trim()
    }

    /** 按行应用排除正则；模式非法时原样返回，不因参数写错而让整个调用失败。 */
    private fun applyExclude(text: String, pattern: String): String {
        if (pattern.isBlank()) return text
        val regex = runCatching { Regex(pattern) }.getOrNull() ?: return text
        return text.lines().joinToString("\n") { line ->
            if (regex.containsMatchIn(line)) "[已过滤]" else line
        }
    }
}
