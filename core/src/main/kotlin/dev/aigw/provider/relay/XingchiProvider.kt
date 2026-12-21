package dev.aigw.provider.relay

/**
 * 星驰（api.xingchiapi.com）公益站。
 *
 * 只开 `/v1/responses`、客户端白名单、只接受流式；无 /v1/usage。
 */
class XingchiProvider : Sub2ApiProvider(
    id = ID,
    displayName = "星驰",
    host = "https://api.xingchiapi.com",
    defaultModels = listOf("gpt-6.3-astra"),
) {
    companion object {
        const val ID = "xingchi"
    }
}
