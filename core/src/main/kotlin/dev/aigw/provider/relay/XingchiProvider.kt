package dev.aigw.provider.relay

/**
 * 星驰（api.xingchiapi.com）公益站。
 *
 * 只开 `/v1/responses`、客户端白名单、只接受流式；有 /v1/usage 可查余额（USD）。
 */
class XingchiProvider(dataDir: java.io.File) : Sub2ApiProvider(
    id = ID,
    displayName = "星驰",
    host = "https://api.xingchiapi.com",
    defaultModels = listOf("gpt-6.3-astra"),
    hasUsage = true,
    budgetFile = java.io.File(dataDir, "$ID-turn-budget.json"),
) {
    companion object {
        const val ID = "xingchi"
    }
}
