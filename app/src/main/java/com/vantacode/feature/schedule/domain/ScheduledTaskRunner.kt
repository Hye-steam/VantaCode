package com.vantacode.feature.schedule.domain

import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.domain.model.AgentContext
import com.vantacode.feature.agent.domain.model.AgentMode
import com.vantacode.feature.agent.domain.session.MessagePersistenceUseCase
import com.vantacode.feature.agent.domain.session.SessionUseCase
import com.vantacode.feature.agent.domain.tool.ToolRegistry
import com.vantacode.feature.agent.domain.workflow.AgentEvent
import com.vantacode.feature.agent.domain.workflow.AgentWorkflow
import com.vantacode.feature.agent.presentation.MessageRole
import com.vantacode.feature.schedule.data.dao.ScheduledTaskDao
import com.vantacode.feature.schedule.data.entity.ScheduleMode
import com.vantacode.feature.schedule.data.entity.ScheduledTaskEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.toList

/**
 * 定时任务执行器：把一个任务的提示词交给 Agent 完整跑一轮，并把结果写回数据库。
 *
 * 刻意不经过 AIAgentViewModel：ViewModel 绑定 viewModelScope，App 进后台或被系统回收时
 * 协程会被取消，定时任务就永远跑不完。这里直接调 [AgentWorkflow] 接口，由 Worker 的
 * 协程作用域托管。
 */
@Singleton
class ScheduledTaskRunner @Inject constructor(
    private val agentWorkflow: AgentWorkflow,
    private val toolRegistry: ToolRegistry,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val dao: ScheduledTaskDao,
    private val notifier: TaskNotifier
) {
    /**
     * 执行单个任务并记录结果。
     *
     * 执行完成后无论成败都会推进 [ScheduledTaskEntity.nextRunAt]，
     * 否则失败的任务会在每次轮询时反复重试、把额度烧光。
     */
    suspend fun run(task: ScheduledTaskEntity): RunOutcome {
        val startedAt = System.currentTimeMillis()
        val projectRoot = task.projectRoot?.takeIf { it.isNotBlank() }
            ?: sessionUseCase.getMostRecentSessionOfWorkspace("")?.workspacePath
            ?: return finish(task, startedAt, RunOutcome.Failure("没有可用的项目目录"))

        val session = sessionUseCase.newSessionEntity(workspacePath = projectRoot)
            .copy(title = "定时 · ${task.title}".take(SessionUseCase.TITLE_MAX))
        sessionUseCase.upsertSession(session)
        val sessionId = session.id

        // 用户消息先落库，和手动发起的对话保持同一条链路，会话记录才完整
        messagePersistenceUseCase.persist(
            sessionId = sessionId,
            role = MessageRole.USER,
            content = task.prompt,
            isContextExcluded = false
        )

        val context = AgentContext(
            currentFile = null,
            selectedCode = null,
            projectRoot = projectRoot,
            language = null,
            sessionId = sessionId,
            mode = AgentMode.AUTO
        )

        val outcome = runCatching {
            val events = agentWorkflow
                .executeEvents(task.prompt, context, toolRegistry.getAvailableTools())
                .toList()
            summarize(events)
        }.getOrElse { error ->
            FileLogger.e(TAG, "定时任务执行失败: ${task.title}", error)
            RunOutcome.Failure(error.message ?: error::class.simpleName.orEmpty())
        }

        return finish(task, startedAt, outcome, sessionId)
    }

    /**
     * 临时跑一轮，不进任务表、不推 nextRunAt、不发通知。
     *
     * 供主动问候使用：它不是用户配的定时任务，只是后台起一个会话自己说句话，
     * 结果就落在那个会话里等用户看到，不需要额外的通知。
     */
    suspend fun runEphemeral(title: String, prompt: String, projectRoot: String): RunOutcome {
        val session = sessionUseCase.newSessionEntity(workspacePath = projectRoot)
            .copy(title = title.take(SessionUseCase.TITLE_MAX))
        sessionUseCase.upsertSession(session)
        val sessionId = session.id

        val context = AgentContext(
            currentFile = null,
            selectedCode = null,
            projectRoot = projectRoot,
            language = null,
            sessionId = sessionId,
            mode = AgentMode.AUTO
        )

        return runCatching {
            val events = agentWorkflow
                .executeEvents(prompt, context, toolRegistry.getAvailableTools())
                .toList()
            summarize(events)
        }.getOrElse { error ->
            FileLogger.e(TAG, "临时执行失败: $title", error)
            RunOutcome.Failure(error.message ?: error::class.simpleName.orEmpty())
        }
    }

    /** 从事件流里取最终结论：优先用错误，其次用最后一条可见的助手文本。 */
    private fun summarize(events: List<AgentEvent>): RunOutcome {
        val failure = events.filterIsInstance<AgentEvent.Failed>().lastOrNull()
        if (failure != null) {
            return RunOutcome.Failure(failure.error.ifBlank { "执行失败" })
        }
        val text = events
            .filterIsInstance<AgentEvent.AssistantDelta>()
            .lastOrNull()
            ?.accumulated
            ?.trim()
            .orEmpty()
        return RunOutcome.Success(text.take(SUMMARY_MAX_CHARS))
    }

    private suspend fun finish(
        task: ScheduledTaskEntity,
        startedAt: Long,
        outcome: RunOutcome,
        sessionId: String? = null
    ): RunOutcome {
        val nextRunAt = when (task.mode) {
            ScheduleMode.INTERVAL -> startedAt + task.intervalMinutes.coerceAtLeast(
                ScheduledTaskEntity.MIN_INTERVAL_MINUTES
            ) * 60_000L
            ScheduleMode.DAILY -> nextDailyAt(startedAt, task.dailyAt)
        }
        dao.recordRun(
            id = task.id,
            ranAt = startedAt,
            status = if (outcome is RunOutcome.Success) "success" else "error",
            message = when (outcome) {
                is RunOutcome.Success -> outcome.summary.ifBlank { "已完成" }
                is RunOutcome.Failure -> outcome.reason
            },
            sessionId = sessionId,
            nextRunAt = nextRunAt
        )
        // 跑完就通知：后台任务不提醒的话，用户不主动开 App 永远不知道结果
        runCatching {
            notifier.notifyFinished(
                task = task,
                success = outcome is RunOutcome.Success,
                message = when (outcome) {
                    is RunOutcome.Success -> outcome.summary.ifBlank { "已完成" }
                    is RunOutcome.Failure -> outcome.reason
                }
            )
        }
        return outcome
    }

    sealed interface RunOutcome {
        data class Success(val summary: String) : RunOutcome
        data class Failure(val reason: String) : RunOutcome
    }

    /**
     * 算出下一次「每天 HH:mm」的时刻。
     *
     * 从今天的目标时刻起算，已经过了就推到明天。跨天用 Calendar 加天数而不是
     * 固定加 86400000：夏令时和时区调整时后者会偏一小时。
     */
    private fun nextDailyAt(now: Long, dailyAt: String?): Long {
        val parts = dailyAt?.split(":")
        val hour = parts?.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 9
        val minute = parts?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now) cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    companion object {
        private const val TAG = "ScheduledTaskRunner"
        private const val SUMMARY_MAX_CHARS = 200
    }
}
