package com.vantacode.feature.schedule.domain

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.vantacode.R
import com.vantacode.feature.schedule.data.entity.ScheduledTaskEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 定时任务完成后的系统通知。
 *
 * 之前任务跑完只往数据库写一行结果，用户不主动打开 App 就永远不知道跑完了——
 * 定时任务在后台的意义就没了。这里补上通知这一环。
 */
@Singleton
class TaskNotifier @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun notifyFinished(task: ScheduledTaskEntity, success: Boolean, message: String) {
        ensureChannel()
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return

        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val pending = launch?.let {
            PendingIntent.getActivity(
                context,
                task.id.toInt(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val title = if (success) "定时任务已完成" else "定时任务执行失败"
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("$title · ${task.title}")
            .setContentText(message.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.take(400)))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(task.id.toInt(), notification)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = CHANNEL_DESC
            }
        )
    }

    companion object {
        private const val CHANNEL_ID = "scheduled_task"
        private const val CHANNEL_NAME = "定时任务"
        private const val CHANNEL_DESC = "定时任务执行完成或失败时提醒"
    }
}
