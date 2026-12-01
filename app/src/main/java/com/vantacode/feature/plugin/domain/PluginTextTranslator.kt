package com.vantacode.feature.plugin.domain

/**
 * 插件商店文本翻译。
 *
 * 商店里的名称与描述可能是纯英文（第三方插件普遍如此），这里用用户已配置的模型
 * 把它们翻成中文本地化文本。翻译结果只用于展示，不写回索引。
 */
interface PluginTextTranslator {

    /**
     * 批量翻译。返回 id 到译文的映射。
     *
     * 单条失败不影响其它条：失败的条目不会出现在结果里，调用方保留原文即可。
     *
     * @param items 待翻译条目，id 用于回填
     * @param onProgress 已完成条数与总数，用于进度提示
     */
    suspend fun translate(
        items: List<Item>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Map<String, Result>

    /**
     * @param id 插件 id
     * @param name 英文名称，可为空
     * @param description 英文描述，可为空
     */
    data class Item(val id: String, val name: String, val description: String)

    /** @param name 译文，空表示该字段无需翻译或翻译失败 */
    data class Result(val name: String, val description: String)
}
