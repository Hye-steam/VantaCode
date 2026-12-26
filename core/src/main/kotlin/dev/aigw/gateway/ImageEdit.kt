package dev.aigw.gateway

internal object ImageEdit {
    private val boundaryParam = Regex("""(?i);\s*boundary\s*=\s*(?:"([^"]+)"|([^;\s]+))\s*(?=;|$)""")
    private val nameParam = Regex("""(?i);\s*name\s*=\s*(?:"([^"]+)"|([^;\s]+))\s*(?=;|$)""")
    private const val PREFIX = "mengma/"

    fun boundary(contentType: String): String? {
        if (!contentType.substringBefore(';').trim().equals("multipart/form-data", true)) return null
        val match = boundaryParam.findAll(contentType).singleOrNull() ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.takeIf { value ->
            value.length <= 70 && value.all { it.code in 32..126 } && value.last() != ' '
        }
    }

    private fun ByteArray.matchesAt(offset: Int, part: ByteArray): Boolean =
        offset >= 0 && offset <= size - part.size && part.indices.all { this[offset + it] == part[it] }

    fun prepare(boundary: String, bytes: ByteArray): ByteArray? {
        val marker = "--$boundary".toByteArray()
        val crlf = "\r\n".toByteArray()
        val endHeaders = "\r\n\r\n".toByteArray()
        val closing = "--".toByteArray()
        var at = 0
        var modelStart = -1
        var image = false
        var parts = 0
        while (bytes.matchesAt(at, marker)) {
            at += marker.size
            if (bytes.matchesAt(at, closing)) {
                if (modelStart < 0 || !image) return null
                return ByteArray(bytes.size - PREFIX.length).also { out ->
                    bytes.copyInto(out, endIndex = modelStart)
                    bytes.copyInto(out, destinationOffset = modelStart, startIndex = modelStart + PREFIX.length)
                }
            }
            if (!bytes.matchesAt(at, crlf) || ++parts > 256) return null
            at += crlf.size
            val headEnd = (at until minOf(at + 16384, bytes.size)).firstOrNull { bytes.matchesAt(it, endHeaders) } ?: return null
            val header = String(bytes, at, headEnd - at, Charsets.ISO_8859_1).lineSequence()
                .singleOrNull { it.startsWith("Content-Disposition:", true) } ?: return null
            val name = nameParam.find(header)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return null
            val start = headEnd + endHeaders.size
            // 仅匹配完整的分隔行，文件内容不做字符串转码。
            val end = (start until bytes.size).firstOrNull { i ->
                bytes[i] == crlf[0] && bytes.matchesAt(i, crlf) && bytes.matchesAt(i + 2, marker) &&
                    (bytes.matchesAt(i + 2 + marker.size, crlf) || bytes.matchesAt(i + 2 + marker.size, closing))
            } ?: return null
            when (name) {
                "model" -> {
                    if (modelStart >= 0 || end - start !in 8..256 || header.contains("filename=", true)) return null
                    val value = String(bytes, start, end - start, Charsets.US_ASCII)
                    if (!value.startsWith(PREFIX) || !value.removePrefix(PREFIX).matches(Regex("[A-Za-z0-9._-]+"))) return null
                    modelStart = start
                }
                "image" -> if (end > start) image = true
            }
            at = end + crlf.size
        }
        return null
    }
}
