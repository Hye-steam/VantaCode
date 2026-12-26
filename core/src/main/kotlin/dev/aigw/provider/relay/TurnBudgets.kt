package dev.aigw.provider.relay

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.util.Http
import dev.aigw.util.str
import java.io.File
import java.security.MessageDigest

internal class TurnBudgets(private val file: File) {
    private val limits by lazy {
        runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrElse { JsonObject() }
    }

    @Synchronized
    private fun current(scope: String, lowerTo: Int? = null): Int {
        val now = System.currentTimeMillis()
        limits.entrySet().removeIf { (_, value) ->
            !value.isJsonObject || now - (value.asJsonObject.str("at").toLongOrNull() ?: 0) !in 0L until 3_600_000L
        }
        val previous = limits.getAsJsonObject(scope)?.str("limit")?.toIntOrNull()?.takeIf { it in 0..99 } ?: 100
        if (lowerTo == null || previous <= lowerTo) return previous
        limits.add(scope, JsonObject().apply {
            addProperty("limit", lowerTo)
            addProperty("at", now)
        })
        runCatching { file.writeText(limits.toString()) }
        return lowerTo
    }

    fun request(key: String, model: String, body: JsonObject, send: () -> Http.Result): Http.Result {
        val scope = MessageDigest.getInstance("SHA-256").digest("$key|$model".toByteArray()).joinToString("") { "%02x".format(it) }
        val input = body.getAsJsonArray("input")
        val first = ResponsesWire.packInput(input, current(scope))
        body.add("input", first)
        val response = send()
        if (response.status != 400) return response
        val sent = ResponsesWire.countModelTurns(first)
        val limit = ResponsesWire.turnBudget(response.body, sent) ?: return response
        val retry = ResponsesWire.packInput(input, current(scope, limit))
        if (ResponsesWire.countModelTurns(retry) >= sent) return response
        body.add("input", retry)
        return send()
    }
}
