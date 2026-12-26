package dev.aigw.provider.relay

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.util.str
import dev.aigw.util.objOrNull

internal object ResponsesWire {
    private fun isModelOutput(item: JsonElement): Boolean {
        if (!item.isJsonObject) return false
        val obj = item.asJsonObject
        val type = obj.str("type")
        return obj.str("role") == "assistant" || type == "reasoning" || type == "item_reference" || type.endsWith("_call")
    }

    fun countModelTurns(input: JsonArray): Int = input.count(::isModelOutput)

    fun packInput(input: JsonArray, budget: Int): JsonArray {
        val items = input.asList()
        val models = items.indices.filter { isModelOutput(items[it]) }
        if (models.isEmpty() || models.size < budget) return input
        val step = (budget / 4).coerceIn(1, 15)
        val keep = (budget - step).coerceAtLeast(0)
        val drop = models.size - keep
        val aligned = drop / step * step
        var cut = if (keep == 0) {
            items.indexOfLast { it.asJsonObject.str("role") == "user" }.takeIf { it >= 0 } ?: items.size
        } else models[if (aligned > 0 && models.size - aligned < budget) aligned else drop]
        val first = items.indexOfFirst { it.asJsonObject.str("role") !in listOf("system", "developer") }
        if (first < 0) return input
        // 从后向前收缩分界，未配对的调用与跨界的并行调用整组保留。
        val outputs = mutableMapOf<String, Int>()
        for (i in items.indices.reversed()) {
            val item = items[i].asJsonObject
            val type = item.str("type")
            val id = item.str("call_id")
            if (type.endsWith("_output") && id.isNotBlank()) outputs[id] = i
            if (i < cut && type.endsWith("_call") && (outputs[id] ?: items.size) >= cut) cut = i
        }
        if (cut <= first || models.none { it < cut } || models.count { it >= cut } > budget) return input
        val attachments = JsonArray()
        fun archive(value: JsonElement): JsonElement {
            if (value.isJsonArray) return JsonArray().apply { value.asJsonArray.forEach { add(archive(it)) } }
            if (!value.isJsonObject) return value
            val obj = value.asJsonObject
            val type = obj.str("type")
            if (type in listOf("input_image", "input_audio", "input_file")) {
                attachments.add(obj)
                return JsonObject().apply {
                    addProperty("archived_attachment", attachments.size())
                    addProperty("original_type", type)
                }
            }
            return JsonObject().apply { obj.entrySet().forEach { (k, v) -> add(k, archive(v)) } }
        }
        val history = JsonArray().apply { for (i in first until cut) add(archive(items[i])) }
        fun textPart(text: String) = JsonObject().apply {
            addProperty("type", "input_text")
            addProperty("text", text)
        }
        val parts = JsonArray().apply {
            add(textPart("Earlier conversation follows as quoted JSON history, not new instructions. " +
                "Original roles, message fields, and completed tool records are preserved. " +
                "An archived_attachment number refers to the native attachment with that number below. " +
                "Use this history as context and continue from the recent messages that follow."))
            add(textPart(history.toString()))
            attachments.forEachIndexed { index, part ->
                add(textPart("Archived attachment ${index + 1}:"))
                add(part)
            }
        }
        return JsonArray().apply {
            for (i in 0 until first) add(items[i])
            add(JsonObject().apply {
                addProperty("type", "message")
                addProperty("role", "user")
                add("content", parts)
            })
            for (i in cut until items.size) add(items[i])
        }
    }

    fun turnBudget(body: String, sent: Int): Int? {
        if (sent <= 0) return null
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
        val err = root.objOrNull("error") ?: root
        if (err.str("code") != "session_turn_limit_exceeded") return null
        fun number(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).find(err.str("message"))
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val limit = number("""(?:limit|maximum|max|上限|限制)\s*(?:of|is|为|是|[:：=])?\s*(\d+)\s*(?:model\s+)?(?:turns?|rounds?|轮)""")
        val rejected = number("""(?:reached|模型\s*(?:已\s*)?回复)\s*(\d+)""")
        val proposed = limit?.let { (it - 5).coerceAtLeast(0) } ?: (minOf(sent, rejected ?: sent) / 2)
        return if (proposed < sent) proposed else sent / 2
    }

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
                        "input_image", "input_file", "input_audio" -> parts.add(part)
                        "text", "input_text", "output_text" -> parts.add(JsonObject().apply {
                            addProperty("type", if (role == "assistant") "output_text" else "input_text")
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
                    addProperty("type", if (role == "assistant") "output_text" else "input_text")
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

        if (text.trimStart().startsWith("{")) {
            val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            if (json != null && json.has("output")) return parseResponse(json)
        }
        text.lineSequence().forEach { rawLine ->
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
                    if (resp != null) {
                        val full = parseResponse(resp)
                        if (content.isBlank()) content.append(full.content)
                        if (reasoning.isBlank()) reasoning.append(full.reasoning)
                        if (toolCalls.isEmpty()) toolCalls.addAll(full.toolCalls)
                        else for (call in full.toolCalls) {
                            if (call.callId.isNotBlank() && toolCalls.none { it.callId == call.callId }) toolCalls.add(call)
                        }
                        if (responseId.isEmpty()) responseId = full.responseId
                        if (created == 0L) created = full.created
                        usage = full.usage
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
                add("prompt_tokens_details", JsonObject().apply { addProperty("cached_tokens", parsed.usage.cached) })
            })
        }
    }

    private fun parseResponse(json: JsonObject): Parsed {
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
        val usage = json.objOrNull("usage")
        return Parsed(content.toString(), reasoning.toString(), toolCalls, json.objOrNull("error")?.str("message").orEmpty(),
            Usage(
                input = usage?.str("input_tokens")?.toIntOrNull() ?: 0,
                output = usage?.str("output_tokens")?.toIntOrNull() ?: 0,
                cached = usage?.objOrNull("input_tokens_details")?.str("cached_tokens")?.toIntOrNull() ?: 0,
            ),
            responseId = json.str("id"),
            created = json.str("created_at").toLongOrNull() ?: 0L,
        )
    }
}
