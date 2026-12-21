package dev.aigw.provider.relay

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * sub2api 系公益站共用的协议转换。
 *
 * 这类站点（星驰 / 贾维斯 / KEY RUO / OpenMinds）只开 `/v1/responses`，
 * `/v1/chat/completions` 会回 chat_completions_disabled；客户端还有白名单，
 * 裸 curl 的 UA 会回 403 client_not_allowed。所以请求体要转成 Responses 的
 * `input[]` 形态，带上 codex_cli_rs 的 UA 与 originator，再把回程的 SSE
 * 翻回 chat.completion.chunk。
 *
 * 转换规则与 [dev.aigw.provider.chatgpt.ChatGptProvider] 的 toCodexBody 同源，
 * 差异是这里不需要 store=false / include 那套 Codex 专属字段。
 */
internal object ResponsesWire {

    /** 白名单认的客户端签名：UA 前缀 codex_cli_rs/，originator 用官方值。 */
    const val CLIENT_UA = "codex_cli_rs/0.163.0 (Linux; Android; aigw-gateway)"
    const val CLIENT_ORIGINATOR = "codex_cli_rs"

    /** 把 content（字符串或片段数组）压成纯文本。 */
    fun textOf(content: JsonElement?): String {
        if (content == null || content.isJsonNull) return ""
        if (content.isJsonPrimitive) return content.asString
        if (!content.isJsonArray) return ""
        val sb = StringBuilder()
        content.asJsonArray.forEach { el ->
            val obj = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
            val text = obj.get("text")?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
            sb.append(text)
        }
        return sb.toString()
    }

    /**
     * OpenAI `chat/completions` → Responses `input[]`。
     *
     * 差异点：messages → input[]、system 变 developer、assistant 的 tool_calls
     * 拆成独立的 function_call 条目、tool 角色变 function_call_output、
     * 图片 image_url 变 input_image。
     */
    fun toResponsesBody(body: JsonObject, model: String, forceStream: Boolean): JsonObject {
        val input = JsonArray()
        body.get("messages")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
            val msg = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
            val role = msg.get("role")?.takeIf { it.isJsonPrimitive }?.asString
                ?.lowercase() ?: return@forEach
            val content = msg.get("content")

            if (role == "assistant") {
                msg.get("tool_calls")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { callEl ->
                    val call = runCatching { callEl.asJsonObject }.getOrNull() ?: return@forEach
                    val fn = call.get("function")?.takeIf { it.isJsonObject }?.asJsonObject
                    input.add(JsonObject().apply {
                        addProperty("type", "function_call")
                        addProperty("call_id", call.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                        addProperty("name", fn?.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                        addProperty(
                            "arguments",
                            fn?.get("arguments")?.takeIf { it.isJsonPrimitive }?.asString ?: "{}",
                        )
                    })
                }
            }

            if (role == "tool") {
                input.add(JsonObject().apply {
                    addProperty("type", "function_call_output")
                    addProperty("call_id", msg.get("tool_call_id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                    addProperty("output", textOf(content))
                })
                return@forEach
            }

            val parts = JsonArray()
            if (content != null && content.isJsonArray) {
                content.asJsonArray.forEach { partEl ->
                    val part = runCatching { partEl.asJsonObject }.getOrNull() ?: return@forEach
                    when (part.get("type")?.takeIf { it.isJsonPrimitive }?.asString) {
                        "text" -> parts.add(JsonObject().apply {
                            addProperty("type", "input_text")
                            addProperty("text", part.get("text")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                        })
                        "image_url" -> {
                            val url = part.get("image_url")?.let { iu ->
                                if (iu.isJsonObject) iu.asJsonObject.get("url")?.takeIf { it.isJsonPrimitive }?.asString
                                else iu.takeIf { it.isJsonPrimitive }?.asString
                            }
                            if (!url.isNullOrBlank()) parts.add(JsonObject().apply {
                                addProperty("type", "input_image")
                                addProperty("image_url", url)
                            })
                        }
                    }
                }
            } else {
                val text = textOf(content)
                if (text.isNotBlank()) parts.add(JsonObject().apply {
                    addProperty("type", "input_text")
                    addProperty("text", text)
                })
            }
            if (parts.size() == 0) return@forEach

            input.add(JsonObject().apply {
                addProperty("type", "message")
                addProperty("role", if (role == "system") "developer" else role)
                add("content", parts)
            })
        }

        return JsonObject().apply {
            addProperty("model", model)
            add("input", input)
            // 部分站点只接受流式（stream:false 会回 stream_required / 502），
            // 所以由调用方决定是否强制 true。
            addProperty("stream", forceStream)
            addProperty("store", false)

            val tools = body.get("tools")?.takeIf { it.isJsonArray }?.asJsonArray
            if (tools != null && tools.size() > 0) {
                val out = JsonArray()
                tools.forEach { tEl ->
                    val t = runCatching { tEl.asJsonObject }.getOrNull() ?: return@forEach
                    val fn = t.get("function")?.takeIf { it.isJsonObject }?.asJsonObject
                    if (t.get("type")?.takeIf { it.isJsonPrimitive }?.asString == "function" && fn != null) {
                        out.add(JsonObject().apply {
                            addProperty("type", "function")
                            addProperty("name", fn.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                            addProperty("description", fn.get("description")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                            add("parameters", fn.get("parameters") ?: JsonObject().apply {
                                addProperty("type", "object")
                                add("properties", JsonObject())
                            })
                        })
                    }
                }
                if (out.size() > 0) {
                    add("tools", out)
                    body.get("tool_choice")?.let { add("tool_choice", it) }
                        ?: addProperty("tool_choice", "auto")
                }
            }
            body.get("reasoning_effort")?.takeIf { it.isJsonPrimitive }?.asString?.let { effort ->
                add("reasoning", JsonObject().apply { addProperty("effort", effort) })
            }
        }
    }

    /** Responses SSE 解析结果。 */
    class Parsed(
        val content: String,
        val reasoning: String,
        val toolCalls: List<ToolCall>,
        val error: String,
        val usage: Usage,
        val responseId: String = "",
        val created: Long = 0,
    )

    class ToolCall(val callId: String, val name: String, val arguments: String)

    class Usage(val input: Int = 0, val output: Int = 0, val cached: Int = 0)

    /**
     * 解析 Responses API 的 SSE。
     *
     * 关键事件：response.output_text.delta → 正文；
     * response.reasoning_summary_text.delta / response.reasoning_text.delta → 思考；
     * response.output_item.done → function_call 完整条目；
     * response.completed → 收尾，可能带完整 output 兜底；response.failed / error → 错误。
     */
    fun parseSse(text: String): Parsed {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        var error = ""
        val toolCalls = mutableListOf<ToolCall>()
        var usage = Usage()
        var responseId = ""
        var created = 0L

        if (!text.contains("data:")) {
            return Parsed("", "", emptyList(), "Responses API returned no SSE events", Usage())
        }
        text.split('\n').forEach { rawLine ->
            val line = rawLine.trim()
            if (!line.startsWith("data:")) return@forEach
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return@forEach
            val obj = runCatching { JsonParser.parseString(payload).asJsonObject }.getOrNull() ?: return@forEach
            val type = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (type == "response.created") {
                obj.get("response")?.takeIf { it.isJsonObject }?.asJsonObject?.let { response ->
                    responseId = response.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    created = response.get("created_at")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                }
            }

            when (type) {
                "response.output_text.delta" -> {
                    obj.get("delta")?.takeIf { it.isJsonPrimitive }?.asString?.let { content.append(it) }
                }
                "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                    obj.get("delta")?.takeIf { it.isJsonPrimitive }?.asString?.let { reasoning.append(it) }
                }
                "response.output_item.done" -> {
                    val item = obj.get("item")?.takeIf { it.isJsonObject }?.asJsonObject
                    if (item != null && item.get("type")?.takeIf { it.isJsonPrimitive }?.asString == "function_call") {
                        toolCalls.add(
                            ToolCall(
                                callId = item.get("call_id")?.takeIf { it.isJsonPrimitive }?.asString
                                    ?: item.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                                name = item.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                                arguments = item.get("arguments")?.takeIf { it.isJsonPrimitive }?.asString ?: "{}",
                            ),
                        )
                    }
                }
                "response.completed" -> {
                    val resp = obj.get("response")?.takeIf { it.isJsonObject }?.asJsonObject
                    // 正文已经流式收完就不重复取；只有整段都没收到 delta 时才用完整 output 兜底
                    if (content.isBlank()) {
                        resp?.get("output")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { itemEl ->
                            val item = runCatching { itemEl.asJsonObject }.getOrNull() ?: return@forEach
                            if (item.get("type")?.takeIf { it.isJsonPrimitive }?.asString != "message") return@forEach
                            item.get("content")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { cEl ->
                                val c = runCatching { cEl.asJsonObject }.getOrNull() ?: return@forEach
                                if (c.get("type")?.takeIf { it.isJsonPrimitive }?.asString == "output_text") {
                                    c.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let { content.append(it) }
                                }
                            }
                        }
                    }
                    resp?.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject?.let { u ->
                        usage = Usage(
                            input = u.get("input_tokens")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                            output = u.get("output_tokens")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                            cached = u.get("input_tokens_details")?.takeIf { it.isJsonObject }?.asJsonObject
                                ?.get("cached_tokens")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                        )
                    }
                }
                "response.failed", "error" -> {
                    error = obj.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: obj.get("response")?.takeIf { it.isJsonObject }?.asJsonObject
                            ?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
                            ?.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: "未知错误"
                }
            }
        }
        return Parsed(content.toString(), reasoning.toString(), toolCalls, error, usage, responseId, created)
    }

    /** 把解析结果转成 chat.completion.chunk 的 delta 帧列表。 */
    fun toChunkFrames(parsed: Parsed, model: String): List<String> {
        val frames = mutableListOf<String>()
        val responseId = parsed.responseId.ifEmpty {
            "chatcmpl-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)
        }
        val created = parsed.created.takeIf { it > 0 } ?: System.currentTimeMillis() / 1000
        if (parsed.reasoning.isNotBlank()) {
            frames.add(chunkFrame(content = "", model = model, reasoning = parsed.reasoning, id = responseId, created = created))
        }
        if (parsed.content.isNotBlank()) frames.add(chunkFrame(content = parsed.content, model = model, id = responseId, created = created))
        parsed.toolCalls.forEachIndexed { i, tc ->
            frames.add(
                JsonObject().apply {
                    addProperty("id", responseId)
                    addProperty("object", "chat.completion.chunk")
                    addProperty("created", created)
                    addProperty("model", model)
                    add("choices", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("index", 0)
                            add("delta", JsonObject().apply {
                                add("tool_calls", JsonArray().apply {
                                    add(JsonObject().apply {
                                        addProperty("index", i)
                                        addProperty("id", tc.callId.ifEmpty { "call_$i" })
                                        addProperty("type", "function")
                                        add("function", JsonObject().apply {
                                            addProperty("name", tc.name)
                                            addProperty("arguments", tc.arguments)
                                        })
                                    })
                                })
                            })
                        })
                    })
                }.toString(),
            )
        }
        frames.add(
            chunkFrame(
                content = "",
                model = model,
                finish = if (parsed.toolCalls.isNotEmpty()) "tool_calls" else "stop",
                id = responseId,
                created = created,
            ),
        )
        return frames
    }

    fun chunkFrame(
        content: String,
        model: String,
        reasoning: String = "",
        finish: String? = null,
        id: String = "chatcmpl-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24),
        created: Long = System.currentTimeMillis() / 1000,
    ): String {
        val delta = JsonObject()
        if (content.isNotEmpty()) delta.addProperty("content", content)
        if (reasoning.isNotEmpty()) delta.addProperty("reasoning_content", reasoning)
        val choice = JsonObject().apply {
            addProperty("index", 0)
            add("delta", delta)
            if (finish != null) addProperty("finish_reason", finish)
        }
        return JsonObject().apply {
            addProperty("id", id)
            addProperty("object", "chat.completion.chunk")
            addProperty("created", created)
            addProperty("model", model)
            add("choices", JsonArray().apply { add(choice) })
        }.toString()
    }

    /** 把解析后的 Responses SSE 转成完整 chat.completion，包含工具调用和用量。 */
    fun completionFromParsed(parsed: Parsed, model: String): JsonObject {
        val message = JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("content", parsed.content)
            if (parsed.reasoning.isNotBlank()) addProperty("reasoning_content", parsed.reasoning)
            if (parsed.toolCalls.isNotEmpty()) {
                add("tool_calls", JsonArray().apply {
                    parsed.toolCalls.forEachIndexed { index, call ->
                        add(JsonObject().apply {
                            addProperty("index", index)
                            addProperty("id", call.callId.ifEmpty { "call_$index" })
                            addProperty("type", "function")
                            add("function", JsonObject().apply {
                                addProperty("name", call.name)
                                addProperty("arguments", call.arguments)
                            })
                        })
                    }
                })
            }
        }
        return JsonObject().apply {
            addProperty("id", parsed.responseId.ifEmpty {
                "chatcmpl-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)
            })
            addProperty("object", "chat.completion")
            addProperty("created", parsed.created.takeIf { it > 0 } ?: System.currentTimeMillis() / 1000)
            addProperty("model", model)
            add("choices", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("index", 0)
                    add("message", message)
                    addProperty("finish_reason", if (parsed.toolCalls.isNotEmpty()) "tool_calls" else "stop")
                })
            })
            add("usage", JsonObject().apply {
                addProperty("prompt_tokens", parsed.usage.input)
                addProperty("completion_tokens", parsed.usage.output)
                addProperty("total_tokens", parsed.usage.input + parsed.usage.output)
            })
        }
    }

    /** 非流式：把 Responses 的 output 转成 chat.completion 结构。 */
    fun completionFromResponse(json: JsonObject, model: String): JsonObject {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = mutableListOf<ToolCall>()
        json.get("output")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { itemEl ->
            val item = runCatching { itemEl.asJsonObject }.getOrNull() ?: return@forEach
            when (item.get("type")?.takeIf { it.isJsonPrimitive }?.asString) {
                "message" -> item.get("content")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { cEl ->
                    val c = runCatching { cEl.asJsonObject }.getOrNull() ?: return@forEach
                    if (c.get("type")?.takeIf { it.isJsonPrimitive }?.asString == "output_text") {
                        c.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let { content.append(it) }
                    }
                }
                "reasoning" -> item.get("summary")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { sEl ->
                    val s = runCatching { sEl.asJsonObject }.getOrNull() ?: return@forEach
                    s.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let { reasoning.append(it) }
                }
                "function_call" -> toolCalls.add(
                    ToolCall(
                        callId = item.get("call_id")?.takeIf { it.isJsonPrimitive }?.asString
                            ?: item.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                        name = item.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(),
                        arguments = item.get("arguments")?.takeIf { it.isJsonPrimitive }?.asString ?: "{}",
                    ),
                )
            }
        }
        val message = JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("content", content.toString())
            if (reasoning.isNotBlank()) addProperty("reasoning_content", reasoning.toString())
            if (toolCalls.isNotEmpty()) {
                add("tool_calls", JsonArray().apply {
                    toolCalls.forEachIndexed { i, tc ->
                        add(JsonObject().apply {
                            addProperty("index", i)
                            addProperty("id", tc.callId.ifEmpty { "call_$i" })
                            addProperty("type", "function")
                            add("function", JsonObject().apply {
                                addProperty("name", tc.name)
                                addProperty("arguments", tc.arguments)
                            })
                        })
                    }
                })
            }
        }
        return JsonObject().apply {
            addProperty(
                "id",
                json.get("id")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: "chatcmpl-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24),
            )
            addProperty("object", "chat.completion")
            addProperty(
                "created",
                json.get("created_at")?.takeIf { it.isJsonPrimitive }?.asLong ?: System.currentTimeMillis() / 1000,
            )
            addProperty("model", model)
            add("choices", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("index", 0)
                    add("message", message)
                    addProperty("finish_reason", if (toolCalls.isNotEmpty()) "tool_calls" else "stop")
                })
            })
        }
    }
}
