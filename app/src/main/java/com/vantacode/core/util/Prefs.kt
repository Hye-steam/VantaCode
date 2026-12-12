package com.vantacode.core.util

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主动问候相关的开关与时间戳。
 *
 * 单独放一个类而不是散在各处：这几个值只有 GreetingWorker 和设置页读写，
 * 语义集中一处才不容易写错键名。
 */
@Singleton
class Prefs @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val sp by lazy {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    /** 是否启用主动问候。默认关闭——没经过用户同意就往会话里插消息不合适。 */
    var greetingEnabled: Boolean
        get() = sp.getBoolean(KEY_ENABLED, false)
        set(value) = sp.edit().putBoolean(KEY_ENABLED, value).apply()

    /** 上次问候时间（epoch 毫秒）。0 表示从没问候过。 */
    var lastGreetingAt: Long
        get() = sp.getLong(KEY_LAST_GREETING, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_GREETING, value).apply()

    /** 用户最后一次发消息的时间，用来判断是否该安静一会儿。 */
    var lastUserActivityAt: Long
        get() = sp.getLong(KEY_LAST_USER_ACTIVITY, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_USER_ACTIVITY, value).apply()

    fun markUserActivity() {
        lastUserActivityAt = System.currentTimeMillis()
    }

    private companion object {
        const val FILE = "vantacode_prefs"
        const val KEY_ENABLED = "greeting_enabled"
        const val KEY_LAST_GREETING = "last_greeting_at"
        const val KEY_LAST_USER_ACTIVITY = "last_user_activity_at"
    }
}
