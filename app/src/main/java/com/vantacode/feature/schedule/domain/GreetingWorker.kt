package com.vantacode.feature.schedule.domain

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.domain.session.SessionUseCase
import com.vantacode.core.util.Prefs
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 主动问候：按不固定的间隔挑个时机，让 Agent 主动说一句话。
 *
 * 刻意不用「每天 9:00 打招呼」那种固定时刻——固定时刻会变成闹钟，
 * 用户第一周觉得贴心，第二周就烦了。这里用「一段时间窗口内随机命中」，
 * 什么时候来不确定，才像 Muse 那种主动冒出来的感觉。
 *
 * 三道闸门防止打扰：
 *   1. 静默时段（默认 23:00-08:00）不发
 *   2. 距上次问候不足最小间隔的发（默认 6 小时）
 *   3. 距用户上次活动不足 [MIN_IDLE_MS] 的不发，避免刚聊完又插一句
 */
@HiltWorker
class GreetingWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParameters: WorkerParameters,
    private val sessionUseCase: SessionUseCase,
    private val runner: ScheduledTaskRunner,
    private val prefs: Prefs
) : CoroutineWorker(context, workerParameters) {

    override suspend fun doWork(): Result {
        if (!prefs.greetingEnabled) return Result.success()

        val now = System.currentTimeMillis()

        // 闸门 1：静默时段
        val hour = java.util.Calendar.getInstance().apply { timeInMillis = now }
            .get(java.util.Calendar.HOUR_OF_DAY)
        if (!inActiveWindow(hour)) return Result.success()

        // 闸门 2：距上次问候太近
        val lastAt = prefs.lastGreetingAt
        if (lastAt > 0 && now - lastAt < MIN_INTERVAL_MS) return Result.success()

        // 闸门 3：用户刚活动过，先不打扰
        val lastUserAt = prefs.lastUserActivityAt
        if (lastUserAt > 0 && now - lastUserAt < MIN_IDLE_MS) return Result.success()

        // 随机跳过：即使所有闸门都过了也只按一定概率发，
        // 否则会变成「每 6 小时准点出现」的新闹钟
        if (Random.nextFloat() > HIT_CHANCE) return Result.success()

        val projectRoot = runCatching {
            sessionUseCase.getMostRecentSessionOfWorkspace("")?.workspacePath
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return Result.success()

        val prompt = buildPrompt(hour)
        val ok = runCatching {
            runner.runEphemeral(
                title = "问候",
                prompt = prompt,
                projectRoot = projectRoot
            )
        }.onFailure { FileLogger.e(TAG, "问候执行失败", it) }.isSuccess

        if (ok) prefs.lastGreetingAt = now
        return Result.success()
    }

    /** 静默时段之外才发。窗口外一律不打扰。 */
    private fun inActiveWindow(hour: Int): Boolean =
        hour in ACTIVE_HOUR_START until ACTIVE_HOUR_END

    /**
     * 按当前时段挑语气。
     *
     * 不写成固定模板：同一句话反复出现会很假。这里给模型一个方向，
     * 具体说什么由它结合记忆里的用户偏好自己组织。
     */
    private fun buildPrompt(hour: Int): String {
        val tone = when (hour) {
            in 5..10 -> "早上，语气轻快，可以问一句今天打算做什么"
            in 11..13 -> "中午，语气轻松，可以提一句吃饭或休息"
            in 14..17 -> "下午，语气平稳，可以问问进度或有没有卡住"
            in 18..21 -> "晚上，语气放松，可以聊一句今天过得怎么样"
            else -> "夜深了，语气安静，提醒一句注意休息"
        }
        return """
            主动和用户打个招呼。现在是${tone}。
            要求：
            - 一到两句话，不要长篇大论，不要罗列清单
            - 结合记忆里关于用户的偏好和最近在做的事，说得具体一点
            - 不要每次都问同样的问题，不要用「有什么可以帮你」这类空话
            - 直接说话，不要加「问候」之类的标题
        """.trimIndent()
    }

    companion object {
        private const val TAG = "GreetingWorker"
        private const val UNIQUE_NAME = "agent-greeting"

        /** 轮询周期。真正的触发时机由随机命中决定，这个只是检查频率。 */
        private const val PERIOD_MINUTES = 60L

        /** 两次问候之间的最小间隔。 */
        private const val MIN_INTERVAL_MS = 6 * 60 * 60 * 1000L

        /** 用户安静多久之后才允许打扰。 */
        private const val MIN_IDLE_MS = 90 * 60 * 1000L

        /** 非静默时段的活跃小时范围（含头不含尾）。 */
        private const val ACTIVE_HOUR_START = 8
        private const val ACTIVE_HOUR_END = 23

        /** 每次检查命中的概率，压低出现频率让它显得「不定时」。 */
        private const val HIT_CHANCE = 0.25f

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<GreetingWorker>(
                PERIOD_MINUTES, TimeUnit.MINUTES
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
