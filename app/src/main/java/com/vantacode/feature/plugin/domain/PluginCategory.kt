package com.vantacode.feature.plugin.domain

import com.vantacode.feature.plugin.data.index.PluginIndexPlugin
import com.vantacode.feature.plugin.data.index.PluginTags

/**
 * 插件商店的分类项。
 *
 * 商店索引里的 tags 只覆盖了一部分插件（43 个里 29 个没有标签），
 * 单靠它会出现一大块「未分类」。所以这里再叠一层按仓库/名称推导的业务分类，
 * 让大多数插件都能落到一个有意义的分组里。
 */
enum class PluginCategory(
    /** 展示用的分类名；走资源文件才会跟随语言，这里保持简单。 */
    val label: String
) {
    ALL("全部"),
    PROVIDER("模型供应商"),
    TOOL("工具"),
    SKILL("技能"),
    AGENT("智能体"),
    MCP("MCP 服务"),
    UI("界面"),
    INTEGRATION("集成"),
    UNCATEGORIZED("其他");

    companion object {
        /** 顶部筛选栏展示的顺序。 */
        val ORDER: List<PluginCategory> = listOf(
            ALL, PROVIDER, TOOL, SKILL, AGENT, MCP, UI, INTEGRATION, UNCATEGORIZED
        )

        /**
         * 从插件推导分类。
         *
         * 先看 tags（作者显式声明的最可信）；没有 tags 时按 id/name 里的关键词猜，
         * 都猜不到归到「其他」。
         */
        fun of(plugin: PluginIndexPlugin): PluginCategory {
            when {
                plugin.tags.contains(PluginTags.PROVIDER) -> return PROVIDER
                plugin.tags.contains(PluginTags.TOOL) -> return TOOL
                plugin.tags.contains(PluginTags.SKILL) -> return SKILL
                plugin.tags.contains(PluginTags.AGENT) -> return AGENT
                plugin.tags.contains(PluginTags.MCP) -> return MCP
                plugin.tags.contains(PluginTags.UI) -> return UI
                plugin.tags.contains(PluginTags.INTEGRATION) -> return INTEGRATION
            }
            return guess(plugin)
        }

        /**
         * 无标签时的兜底推断。
         *
         * 只看 id 和默认语言下的名称——描述里关键词太多，容易误判。
         */
        private fun guess(plugin: PluginIndexPlugin): PluginCategory {
            val haystack = (plugin.id + " " + plugin.name.resolve("")).lowercase()
            return when {
                listOf("provider", "gateway", "api", "model", "llm", "openai", "claude", "gemini", "ollama")
                    .any { haystack.contains(it) } -> PROVIDER
                listOf("skill", "技能").any { haystack.contains(it) } -> SKILL
                listOf("agent", "智能体").any { haystack.contains(it) } -> AGENT
                listOf("mcp").any { haystack.contains(it) } -> MCP
                listOf("theme", "icon", "ui", "界面", "主题", "桌宠", "pet", "widget")
                    .any { haystack.contains(it) } -> UI
                listOf("tool", "工具", "shell", "terminal", "file", "git")
                    .any { haystack.contains(it) } -> TOOL
                listOf("integration", "sync", "connect", "集成", "同步").any { haystack.contains(it) } -> INTEGRATION
                else -> UNCATEGORIZED
            }
        }
    }
}
