package me.rerere.rikkahub.data.db.migrations

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker
import me.rerere.rikkahub.utils.JsonInstant

private const val TAG = "Migration_6_7"

val Migration_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Log.i(TAG, "migrate: start migrate from 6 to 7")
        DatabaseMigrationTracker.onMigrationStart(6, 7)
        db.beginTransaction()
        try {
            // 创建新表结构（不包含messages列）
            db.execSQL(
                """
                CREATE TABLE ConversationEntity_new (
                    id TEXT NOT NULL PRIMARY KEY,
                    assistant_id TEXT NOT NULL DEFAULT '0950e2dc-9bd5-4801-afa3-aa887aa36b4e',
                    title TEXT NOT NULL,
                    nodes TEXT NOT NULL,
                    usage TEXT,
                    create_at INTEGER NOT NULL,
                    update_at INTEGER NOT NULL,
                    truncate_index INTEGER NOT NULL DEFAULT -1
                )
            """.trimIndent()
            )

            val updates = mutableListOf<Array<Any?>>()
            db.query("SELECT id, assistant_id, title, messages, usage, create_at, update_at, truncate_index FROM ConversationEntity")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val assistantId = cursor.getString(1)
                        val title = cursor.getString(2)
                        val messagesJson = cursor.getString(3)
                        val usage = cursor.getString(4)
                        val createAt = cursor.getLong(5)
                        val updateAt = cursor.getLong(6)
                        val truncateIndex = cursor.getInt(7)

                        try {
                            val oldMessages = JsonInstant.decodeFromString<List<UIMessage>>(messagesJson)
                            val newMessages = oldMessages.map { message -> MessageNode.of(message) }
                            val newMessagesJson = JsonInstant.encodeToString(newMessages)
                            updates.add(
                                arrayOf(
                                    id,
                                    assistantId,
                                    title,
                                    newMessagesJson,
                                    usage,
                                    createAt,
                                    updateAt,
                                    truncateIndex
                                )
                            )
                        } catch (e: Exception) {
                            error("Failed to migrate messages for conversation $id: ${e.message}")
                        }
                    }
                }

            // 批量插入数据到新表
            updates.forEach { values ->
                db.execSQL(
                    "INSERT INTO ConversationEntity_new (id, assistant_id, title, nodes, usage, create_at, update_at, truncate_index) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    values
                )
            }

            // 删除旧表
            db.execSQL("DROP TABLE ConversationEntity")

            // 重命名新表
            db.execSQL("ALTER TABLE ConversationEntity_new RENAME TO ConversationEntity")

            db.setTransactionSuccessful()

            Log.i(TAG, "migrate: migrate from 6 to 7 success (${updates.size} conversations updated)")
        } finally {
            db.endTransaction()
            DatabaseMigrationTracker.onMigrationEnd()
        }
    }
}
