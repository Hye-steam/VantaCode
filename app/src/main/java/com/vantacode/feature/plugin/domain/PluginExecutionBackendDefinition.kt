package com.vantacode.feature.plugin.domain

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
    val capabilities: PluginBackendCapabilities
) {
    /** 全局唯一 id，与 [ExecutionBackendRegistry] 的插件后端命名一致。 */
    val key: String get() = "$pluginId:$localId"
}

/**
 * 插件清单里声明的能力矩阵（字符串枚举）。
 *
 * 与宿主的 [com.vantacode.feature.agent.domain.container.BackendCapabilities] 分开：
 * 那个用布尔值与枚举，这个直接对应清单里的字符串，避免解析时就报错。
 */
data class PluginBackendCapabilities(
    val filesystem: Boolean = true,
    val command: Boolean = true,
    val terminal: Boolean = true,
    val fileWatch: Boolean = false,
    val portForward: Boolean = false,
    val isRemoteEnvironment: Boolean = false,
    val workspaceDiscovery: String = PluginBackendDiscoveryModes.SCAN,
    val projectConfigLocation: String = PluginBackendConfigLocations.WORKSPACE_DIR
)
