package dev.aigw.provider.relay

/**
 * 贾维斯（jarvisai.to）公益站。
 *
 * 与星驰同一套 sub2api 形态，差异：无客户端白名单、无 /v1/usage。
 */
class JarvisProvider : Sub2ApiProvider(
    id = ID,
    displayName = "贾维斯",
    host = "https://jarvisai.to",
    defaultModels = listOf("gpt-6.1-sol", "gpt-6-astra", "gpt-6.3-astra"),
    forceStream = true,
) {
    companion object {
        const val ID = "jarvis"
    }
}
