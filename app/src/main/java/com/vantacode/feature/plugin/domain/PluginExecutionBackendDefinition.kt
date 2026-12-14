package com.vantacode.feature.plugin.domain

import com.vantacode.feature.agent.domain.container.BackendCapabilities

/**
 * 插件声明的执行后端（`contributes.executionBackends`）。
 *
 * 插件可以提供一个自己的运行环境（容器、远程主机、沙箱），
 * `host.workspaces.*` 用它来判断工作区属于哪个后端、是不是远程环境。
 *
 * [key] 是插件内唯一标识，运行时拼成 `"<pluginId>:<localId>"` 作为全局 id。
 */
data class PluginExecutionBackendDefinition(
    val pluginId: String,
    val localId: String,
    val pluginVersion: String,
    val displayName: String,
    val capabilities: BackendCapabilities
) {
    /** 全局唯一 id，与 [ExecutionBackendRegistry] 的插件后端命名一致。 */
    val key: String get() = "$pluginId:$localId"
}
