package com.vantacode.feature.agent.data.local.entity

/**
 * 落库前的行大小兜底。
 *
 * SQLite 能写入超过 CursorWindow（约 2MB）的行，但读不回来：`SQLiteCursor.fillWindow`
 * 抛 `SQLiteBlobTooBigException: Row too big to fit into CursorWindow`，调用方在主线程
 * 迭代游标时即崩溃。因此任何长度不受控的文本写入路径都必须先封顶。
 */
private const val MAX_ROW_TEXT_BYTES = 150_000
private const val TRUNCATED_MARKER = "…[内容过长，已截断]"

/**
 * 把该行所有长文本字段封顶到安全字节数，供压缩产物这类不受控内容的写入路径使用。
 *
 * 按 UTF-8 字节而非字符计数：中文单字符最多 3 字节，字符数上限约束不住真实占用。
 * 截断落在码点边界，不切出半个代理对。
 */
fun AgentMessageEntity.cappedForStorage(): AgentMessageEntity {
    var changed = false
    fun cap(value: String?): String? {
        if (value == null) return null
        if (value.length.toLong() * 3 <= MAX_ROW_TEXT_BYTES) return value
        val capped = capUtf8Bytes(value, MAX_ROW_TEXT_BYTES)
        if (capped.length == value.length) return value
        changed = true
        return capped + TRUNCATED_MARKER
    }
    val newContent = cap(content).orEmpty()
    val newReasoning = cap(reasoning)
    val newToolCalls = cap(toolCallsJson)
    return if (!changed) this
    else copy(content = newContent, reasoning = newReasoning, toolCallsJson = newToolCalls)
}

private fun capUtf8Bytes(raw: String, maxBytes: Int): String {
    var used = 0
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        val isPair = c.isHighSurrogate() && i + 1 < raw.length && raw[i + 1].isLowSurrogate()
        val charBytes = when {
            isPair -> 4
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            else -> 3
        }
        if (used + charBytes > maxBytes) break
        used += charBytes
        i += if (isPair) 2 else 1
    }
    return if (i >= raw.length) raw else raw.substring(0, i)
}
