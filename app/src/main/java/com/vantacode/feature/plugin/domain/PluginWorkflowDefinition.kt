package com.vantacode.feature.plugin.domain

import com.vantacode.feature.agent.domain.workflow.WorkflowCapabilities
import com.vantacode.feature.plugin.domain.PluginRuntime

/**
 * 插件声明的 Agent 工作流（`contributes.workflows`）。
 *
 * 工作流接管整轮 Agent 循环：宿主把用户输入与工具集交给它，
 * 它自己决定怎么调用模型、怎么产生事件。这样插件可以实现完全不同的
 * 编排策略（多模型投票、固定流程、外部 Agent 接入等）。
 *
 * [key] 是插件内唯一标识，注册到 [com.vantacode.feature.agent.domain.workflow.AgentWorkflowRegistry]
 * 时拼成 `"<pluginId>:<localId>"`。
 */
data class PluginWorkflowDefinition(
    val pluginId: String,
    val localId: String,
    val pluginVersion: String,
    val displayName: String,
    val capabilities: WorkflowCapabilities,
    val handlers: PluginWorkflowHandlersRef,
    val runtime: PluginRuntime
) {
    val key: String get() = "$pluginId:$localId"
}

/**
 * 工作流各阶段的 handler 名，对应 runtime 导出表的稳定键。
 *
 * [startTurn] 是必需的——它负责产出一整轮的事件流；其余可缺省，
 * 缺省时宿主按「不支持该能力」处理，不报错。
 */
data class PluginWorkflowHandlersRef(
    /** 开始一轮，流式返回事件。 */
    val startTurn: String,
    /** 取消进行中的一轮。 */
    val cancelTurn: String? = null,
    /** 压缩会话上下文。 */
    val compact: String? = null,
    /** 生成会话标题。 */
    val generateTitle: String? = null
)
