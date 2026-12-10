package com.vantacode.feature.agent.data.local.database

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.vantacode.core.util.FileLogger

/**
 * 清理超过 CursorWindow 上限的压缩产物行。
 *
 * 背景：5.9.54 的本地降级摘要把每条被丢弃消息都列了一遍，单条 content 达 203 万字符（约 6MB），
 * 写进库后读不回来——`SQLiteCursor.fillWindow` 抛 `SQLiteBlobTooBigException: Row too big to fit
 * into CursorWindow`，而读取发生在主线程的 Flow 收集里，异常直接把进程打崩。结果是那个会话只要
 * 点开就崩，连删除都做不了。
 *
 * 因此修复必须在「读之前」完成：这里在数据库打开时用原生 SQL 定位并处理超大行。
 * 全程不经过 Room 的实体映射，因为一旦映射就会真的去读那行内容，当场崩在自己手里。
 *
 * 处理方式是回退那次压缩：删掉摘要与标记，把被它标记为已压缩的消息恢复成正常历史。
 * 会话因此回到压缩前状态，由修复后的压缩路径重新处理（已限长，不会再写出超大行）。
 */
object AgentDatabaseOversizeRepair : RoomDatabase.Callback() {

    private const val TAG = "AgentOversizeRepair"

    /**
     * 单行文本上限（UTF-8 字节），与写入路径的 `MAX_CONTENT_BYTES` 对齐。
     *
     * 正常写入永远不会超过这个值（落库前已净化），所以超过它的行一定来自未受约束的写入路径，
     * 属于异常数据。CursorWindow 默认 2MB 且要装多行，150KB 的单行已足够逼近危险区，一律回退。
     */
    private const val MAX_ROW_BYTES = 150_000

    override fun onOpen(db: SupportSQLiteDatabase) {
        // 必须在能读之前修完，所以同步执行；启动时这一条 SQL 的代价远小于崩溃。
        runCatching { repair(db) }
            .onFailure { FileLogger.e(TAG, "清理超长压缩行失败（不影响启动）", it) }
    }

    private fun repair(db: SupportSQLiteDatabase) {
        // 只按 length() 判断，不 SELECT content 本身——那正是读不出来的东西。
        val oversize = mutableListOf<Pair<String, String>>()
        db.query(
            "SELECT id, sessionId FROM agent_messages " +
                "WHERE (isContextSummary = 1 OR isCompactionMarker = 1) AND length(content) > ?",
            arrayOf<Any>(MAX_ROW_BYTES)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val sessionId = cursor.getString(1) ?: continue
                oversize += id to sessionId
            }
        }
        if (oversize.isEmpty()) return

        val summaryIds = oversize.map { it.first }
        val sessionIds = oversize.map { it.second }.distinct()

        db.beginTransaction()
        try {
            // 1. 解除被坏摘要标记的压缩关系，让被吞掉的历史重新参与回放。
            summaryIds.chunked(500).forEach { ids ->
                val placeholders = ids.joinToString(",") { "?" }
                db.execSQL(
                    "UPDATE agent_messages SET isCompacted = 0, compactedBySummaryId = NULL " +
                        "WHERE compactedBySummaryId IN ($placeholders)",
                    ids.toTypedArray()
                )
            }
            // 2. 删除坏掉的压缩产物本身。
            summaryIds.chunked(500).forEach { ids ->
                val placeholders = ids.joinToString(",") { "?" }
                db.execSQL("DELETE FROM agent_messages WHERE id IN ($placeholders)", ids.toTypedArray())
            }
            // 3. 清掉这些会话的 input token 锚点，避免继续拿压缩后的锚点误判预算。
            sessionIds.forEach { sessionId ->
                db.execSQL("UPDATE chat_sessions SET lastInputTokens = 0 WHERE id = ?", arrayOf(sessionId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        FileLogger.w(
            TAG,
            "已回退 ${summaryIds.size} 条超长压缩产物，涉及会话 ${sessionIds.joinToString(",")}；" +
                "被恢复的历史消息将在该会话下次加载时重新压缩"
        )
    }
}
