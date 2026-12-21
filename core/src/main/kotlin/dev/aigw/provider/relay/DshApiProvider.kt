package dev.aigw.provider.relay

/**
 * DSH API（dshapi.icu）中转站。
 *
 * 站点没有客户端白名单，`/v1/chat/completions` 与 `/v1/responses` 都能直接调。
 * 默认域名 api.dshapi.icu 在国内会被 DNS 污染，所以维护端点列表并按顺序尝试。
 * 有 /v1/usage 可查余额（USD）。
 */
class DshApiProvider : Sub2ApiProvider(
    id = ID,
    displayName = "DSH API",
    host = "https://dshapi.pw",
    defaultModels = listOf("deepseek-v4.1-flash"),
    hasUsage = true,
    endpoints = listOf(
        "https://dshapi.pw",
        "https://api1.dshapi.icu",
        "https://api2.dshapi.icu",
        "https://api3.dshapi.icu",
        "https://api4.dshapi.icu",
        "https://api5.dshapi.icu",
        "https://api6.dshapi.icu",
        "http://195.72.188.191:8082",
        "https://api.dshapi.icu",
    ),
) {
    companion object {
        const val ID = "dshapi"
    }
}
