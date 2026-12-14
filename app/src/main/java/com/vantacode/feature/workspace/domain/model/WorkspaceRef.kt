package com.vantacode.feature.workspace.domain.model

import kotlinx.serialization.Serializable

/**
 * 工作区的稳定标识：后端实例 + 工作区 id 二元组。
 *
 * 为什么不能只用路径或只用名字：同一个路径可能先属于本地 PRoot 后端、
 * 后属于某个远程 SSH 后端；插件按这个二元组区分，才不会把 A 后端的事件
 * 投递到 B 后端打开的同一个目录。
 *
 * [stableKey] 用长度前缀拼接，避免「ab」+「c」与「a」+「bc」撞成同一个键。
 */
@Serializable
data class WorkspaceRef(
    val backendInstanceId: String,
    val workspaceId: String
) {
    val stableKey: String
        get() = "${backendInstanceId.length}:$backendInstanceId${workspaceId.length}:$workspaceId"

    companion object {
        /** 本地 PRoot 后端的固定实例标识；单机只有一份，不需要随机化。 */
        const val LOCAL_BACKEND_INSTANCE = "local"

        /** 从工作区推导本地后端的 ref。 */
        fun local(workspace: Workspace): WorkspaceRef =
            WorkspaceRef(LOCAL_BACKEND_INSTANCE, workspace.name)
    }
}
