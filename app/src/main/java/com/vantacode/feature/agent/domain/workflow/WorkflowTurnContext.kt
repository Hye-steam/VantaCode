package com.vantacode.feature.agent.domain.workflow

import kotlinx.serialization.json.JsonElement

/**
 * 会话引用：一次运行归属哪个会话。
 *
 * 区分内置会话与插件外部会话，因为两者的 id 来源不同——
 * 内置会话是数据库主键，外部会话是 `<sourceKey>|<sessionId>` 复合 id，
 * 宿主拿它去校验归属、落盘状态时不能混用。
 */
sealed interface SessionRef {
    /** 会话的稳定不透明 id；两种来源都能用同一套逻辑拼 key。 */
    val opaqueId: String

    /** 宿主的 Room 会话。 */
    data class Room(override val opaqueId: String) : SessionRef

    /** 插件外部会话，[opaqueId] 是复合 id。 */
    data class External(override val opaqueId: String) : SessionRef
}

/**
 * 本轮用户输入附带的附件描述。
 *
 * 只带元信息与落盘路径，内容按需读取：插件工作流通过
 * `host.workflows.readAttachment` 分块拉，避免把大文件塞进一次 IPC。
 */
data class TurnAttachment(
    val fileName: String,
    val mimeType: String,
    val localPath: String,
    val isImage: Boolean = false
)

/**
 * 一轮运行的上下文快照。
 *
 * 由宿主在发起时填好交给工作流实现；插件工作流只读，不修改。
 * [workflowState] 是上一次运行留下的自定义状态，插件可自由序列化自己的进度。
 */
data class WorkflowTurnContext(
    /** 本轮唯一运行 id；为空时宿主会生成一个。 */
    val runId: String? = null,
    val sessionRef: SessionRef? = null,
    /** 用户原始输入（未经工作流改写）。 */
    val rawUserRequest: String = "",
    val attachments: List<TurnAttachment> = emptyList(),
    val model: String? = null,
    val providerId: String? = null,
    /** 上一轮由插件自己写入的状态；跨轮延续靠它。 */
    val workflowState: JsonElement? = null,
    /** 状态持久化回调；插件调用它把 [workflowState] 存回会话。 */
    val persistence: WorkflowPersistence? = null
)

/** 工作流状态持久化入口，由宿主实现。 */
interface WorkflowPersistence {
    suspend fun persistWorkflowState(state: JsonElement)
}
