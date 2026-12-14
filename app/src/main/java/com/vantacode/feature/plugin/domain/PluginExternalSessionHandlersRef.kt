package com.vantacode.feature.plugin.domain

/**
 * 插件声明的外部会话处理器集合（`contributes.sessions`）。
 *
 * 插件可以把自己的会话（例如某个远程服务里的对话）暴露到宿主会话列表里，
 * 宿主按这里的 handler 名回调插件 runtime 来拉取、发消息、取消。
 *
 * 每个字段都是 runtime 导出的 handlers 表里的稳定键，为空表示该能力不支持。
 */
data class PluginExternalSessionHandlersRef(
    /** 列出该源下全部会话。 */
    val list: String,
    /** 读单个会话的完整消息。 */
    val read: String,
    /** 往会话里发一条消息。 */
    val send: String,
    /** 取消正在进行的生成。 */
    val cancel: String? = null,
    /** 回答会话里的提问。 */
    val answer: String? = null,
    /** 读取会话附件。 */
    val readAttachment: String? = null
)
