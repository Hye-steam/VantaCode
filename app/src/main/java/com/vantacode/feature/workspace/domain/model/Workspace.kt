package com.vantacode.feature.workspace.domain.model

/** 工作区类型：内部（App 私有 projects 根下）/ 外部本地目录（用户所选设备目录）/ 远程。 */
enum class WorkspaceType {
    INTERNAL,
    EXTERNAL_LOCAL,
    REMOTE
}

/**
 * 一个工作区 = AI 的操作根目录。
 *
 * - [INTERNAL]：App 私有项目根目录（filesDir/projects）下的一个子文件夹，物理上在私有 ext4。
 * - [EXTERNAL_LOCAL]：用户通过系统目录选择器选定的设备本地目录（如 /storage/emulated/0/xxx），
 *   双向直接读写该目录，不复制。删除工作区只解除关联、不删物理文件。
 * - [REMOTE]：远程 SSH 服务器上 remoteWorkspacePath 下的子文件夹。
 *
 * AI 的文件工具与命令执行都以 [path] 为根，切换工作区即切换 AI 的操作范围。
 */
data class Workspace(
    /** 文件夹名，作为唯一标识。 */
    val name: String,
    /** 绝对路径，可直接用于 java.io.File 与容器挂载。 */
    val path: String,
    /** 工作区类型，默认内部工作区，保持旧构造兼容。 */
    val type: WorkspaceType = WorkspaceType.INTERNAL,
    /** 工作区当前是否可用（外部本地目录被移动/删除时为 false），默认可用。 */
    val available: Boolean = true,
    /**
     * 工作区稳定 id。
     *
     * 默认为空时回退到 [name]（见 [id]）；插件层用 [WorkspaceRef] 区分
     * 同一路径在不同执行后端下的归属，那里要的是一个不会因重命名而变的值。
     */
    val workspaceId: String = "",
    /** 所属执行后端 id（如 local / remote-ssh）；由注册方回填。 */
    val backendId: String = "",
    /** 后端实例标识；同一后端重连后会变，用于识别陈旧引用。 */
    val instanceId: String = "",
    /** 所属分组名；插件工作区可按分组归类，内置工作区为空。 */
    val group: String = "",
    /** 是否允许在这个工作区下创建子工作区。 */
    val canCreateChild: Boolean = false,
    /** 是否允许删除；插件声明的工作区可能由插件自己管理生命周期。 */
    val canDelete: Boolean = true
) {
    /** 对外暴露的稳定 id：没显式给就用 name，保证旧数据也能拿到值。 */
    val id: String get() = workspaceId.ifBlank { name }
}
