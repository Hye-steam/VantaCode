package dev.aigw.provider.relay

/**
 * OpenMinds（openminds.one）公益站。
 *
 * 与星驰同一套形态：白名单 + 只接受流式；无 /v1/usage。
 * 每日免费额度需在网页「每日领取」页手动领取，API Key 领不了。
 */
class OpenMindsProvider : Sub2ApiProvider(
    id = ID,
    displayName = "OpenMinds",
    host = "https://openminds.one",
    defaultModels = listOf("gpt-6.1-sol", "gpt-6-astra", "gpt-6.3-astra"),
    forceStream = true,
) {
    companion object {
        const val ID = "openminds"
    }
}
