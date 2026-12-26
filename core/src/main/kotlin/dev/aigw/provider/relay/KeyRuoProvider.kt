package dev.aigw.provider.relay

/**
 * KEY RUO（api.keyruo.com）公益站。
 *
 * 与星驰同一套形态：白名单 + 只接受流式；有 /v1/usage 可查余额（USD）。
 */
class KeyRuoProvider(dataDir: java.io.File) : Sub2ApiProvider(
    id = ID,
    displayName = "KEY RUO",
    host = "https://api.keyruo.com",
    defaultModels = listOf("gpt-6.1-sol"),
    forceStream = true,
    hasUsage = true,
    budgetFile = java.io.File(dataDir, "$ID-turn-budget.json"),
) {
    companion object {
        const val ID = "keyruo"
    }
}
