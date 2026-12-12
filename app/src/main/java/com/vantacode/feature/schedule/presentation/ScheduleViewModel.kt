package com.vantacode.feature.schedule.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vantacode.feature.schedule.data.dao.ScheduledTaskDao
import com.vantacode.feature.schedule.data.entity.ScheduleMode
import com.vantacode.feature.schedule.data.entity.ScheduledTaskEntity
import com.vantacode.feature.schedule.domain.ScheduleWorker
import com.vantacode.feature.schedule.domain.ScheduledTaskRunner
import com.vantacode.feature.schedule.domain.GreetingWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ScheduleViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: ScheduledTaskDao,
    private val runner: ScheduledTaskRunner,
    private val prefs: com.vantacode.core.util.Prefs
) : ViewModel() {

    private val _greetingEnabled = kotlinx.coroutines.flow.MutableStateFlow(prefs.greetingEnabled)

    val tasks: StateFlow<List<ScheduledTaskEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 新建或更新任务。
     *
     * 新任务与刚改过间隔的任务都把 nextRunAt 重排到「现在 + 间隔」，
     * 否则用户新建后要干等一个完整周期才会第一次执行。
     */
    fun save(
        id: Long?,
        title: String,
        prompt: String,
        intervalMinutes: Int,
        projectRoot: String?,
        mode: ScheduleMode = ScheduleMode.INTERVAL,
        dailyAt: String? = null
    ) {
        viewModelScope.launch {
            val interval = intervalMinutes.coerceAtLeast(ScheduledTaskEntity.MIN_INTERVAL_MINUTES)
            val existing = id?.let { dao.findById(it) }
            // 触发方式或参数变了就重排：否则用户改了时刻还得等下个周期才生效
            val unchanged = existing != null &&
                existing.intervalMinutes == interval &&
                existing.mode == mode &&
                existing.dailyAt == dailyAt &&
                existing.projectRoot == projectRoot
            val nextRunAt = if (unchanged) {
                existing.nextRunAt
            } else {
                firstRunAt(mode, interval, dailyAt)
            }
            if (existing == null) {
                dao.insert(
                    ScheduledTaskEntity(
                        title = title.trim(),
                        prompt = prompt.trim(),
                        projectRoot = projectRoot,
                        intervalMinutes = interval,
                        mode = mode,
                        dailyAt = dailyAt,
                        nextRunAt = nextRunAt
                    )
                )
            } else {
                dao.update(
                    existing.copy(
                        title = title.trim(),
                        prompt = prompt.trim(),
                        projectRoot = projectRoot,
                        intervalMinutes = interval,
                        mode = mode,
                        dailyAt = dailyAt,
                        nextRunAt = nextRunAt
                    )
                )
            }
            syncWorker()
        }
    }

    /**
     * 首次执行时刻。
     *
     * 间隔模式从当下算一个周期；每日定点从今天的目标时刻算，已过则推到明天。
     * 新任务不能干等一整天，用户建完就该看到它跑起来。
     */
    private fun firstRunAt(mode: ScheduleMode, intervalMinutes: Int, dailyAt: String?): Long {
        val now = System.currentTimeMillis()
        return when (mode) {
            ScheduleMode.INTERVAL -> now + intervalMinutes * 60_000L
            ScheduleMode.DAILY -> {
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
                cal.timeInMillis
            }
        }
    }

    fun setEnabled(task: ScheduledTaskEntity, enabled: Boolean) {
        viewModelScope.launch {
            // 重新启用时立刻排一次，避免沿用早已过期的 nextRunAt
            val nextRunAt = if (enabled) {
                firstRunAt(task.mode, task.intervalMinutes, task.dailyAt)
            } else {
                task.nextRunAt
            }
            dao.update(task.copy(enabled = enabled, nextRunAt = nextRunAt))
            syncWorker()
        }
    }

    fun delete(task: ScheduledTaskEntity) {
        viewModelScope.launch {
            dao.delete(task)
            syncWorker()
        }
    }

    /** 立即执行一次，便于验证配置是否正确而不必等周期。 */
    fun runNow(task: ScheduledTaskEntity) {
        viewModelScope.launch {
            runner.run(task)
        }
    }

    val greetingEnabled: StateFlow<Boolean> = _greetingEnabled

    /** 主动问候开关。开启时排上 Worker，关闭时撤掉。 */
    fun setGreetingEnabled(enabled: Boolean) {
        prefs.greetingEnabled = enabled
        if (enabled) GreetingWorker.schedule(context) else GreetingWorker.cancel(context)
        _greetingEnabled.value = enabled
    }

    /**
     * 有启用任务才保留轮询，全关时取消，避免无意义的后台唤醒。
     * 每次增删改都要调用：Worker 的存在与否跟任务状态必须一致。
     */
    private suspend fun syncWorker() {
        val enabled = tasks.value.count { it.enabled }
        if (enabled > 0) ScheduleWorker.schedule(context) else ScheduleWorker.cancel(context)
    }
}
