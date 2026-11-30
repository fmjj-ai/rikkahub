package me.rerere.rikkahub.data.db.fts

import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import java.time.Instant

data class MessageSearchResult(
    val nodeId: String,
    val messageId: String,
    val conversationId: String,
    val title: String,
    val updateAt: Instant,
    val snippet: String,
)

enum class MessageSearchSort(val orderBy: String) {
    RELEVANCE("message_fts.rank, c.update_at DESC"),
    NEWEST_FIRST("c.update_at DESC, message_fts.rank"),
    OLDEST_FIRST("c.update_at ASC, message_fts.rank"),
}

private const val TAG = "MessageFtsManager"

/**
 * 建立消息索引用到的表，每次打开数据库时调用（对齐官方仓库设计）：
 * `message_fts` 是 FTS5 虚表，除 `rowid` 外的列均无法走普通 B-Tree 索引；
 * 按 `conversation_id` / `node_id` 直接删除会全表扫描所有历史消息，导致每次生成结束落库耗时激增。
 * 因此使用普通索引表 `message_fts_rowid` 维护 `(conversation_id, node_id) -> fts_rowid` 映射。
 */
internal fun createMessageFtsTables(db: SupportSQLiteDatabase) {
    db.execSQL(
        """
        CREATE VIRTUAL TABLE IF NOT EXISTS message_fts USING fts5(
            text,
            node_id UNINDEXED,
            message_id UNINDEXED,
            conversation_id UNINDEXED,
            title UNINDEXED,
            update_at UNINDEXED,
            tokenize = 'simple'
        )
        """.trimIndent()
    )
    val hasRowidTable = db.query(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'message_fts_rowid'"
    ).use { it.moveToFirst() }
    if (hasRowidTable) return
    db.beginTransaction()
    try {
        db.execSQL(
            """
            CREATE TABLE message_fts_rowid(
                fts_rowid INTEGER PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                node_id TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX index_message_fts_rowid_conv_node ON message_fts_rowid(conversation_id, node_id)"
        )
        db.execSQL(
            """
            INSERT INTO message_fts_rowid(fts_rowid, conversation_id, node_id)
            SELECT rowid, COALESCE(conversation_id, ''), COALESCE(node_id, '')
            FROM message_fts
            """.trimIndent()
        )
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

class MessageFtsManager(private val database: AppDatabase) {

    private val db get() = database.openHelper.writableDatabase

    private fun transactionDatabase(): SupportSQLiteDatabase = db.also {
        check(it.inTransaction()) { "FTS 写入必须在调用方的 Room 事务内执行" }
    }

    fun syncNodesInTransaction(
        conversationId: String,
        previous: List<MessageNode>,
        current: List<MessageNode>,
    ) {
        val target = transactionDatabase()
        val mutations = planFtsNodeMutations(previous, current)
        if (mutations.isEmpty()) return
        // 通过普通索引表定位 rowid 后按主键删除，消除对 FTS5 虚表的全表扫描。
        mutations.map { it.nodeId }.chunked(900).forEach { nodeIds ->
            val placeholders = nodeIds.joinToString(",") { "?" }
            val args = arrayOf<Any>(conversationId, *nodeIds.toTypedArray())
            target.execSQL(
                """
                DELETE FROM message_fts
                WHERE rowid IN (
                    SELECT fts_rowid FROM message_fts_rowid
                    WHERE conversation_id = ? AND node_id IN ($placeholders)
                )
                """.trimIndent(),
                args,
            )
            target.execSQL(
                "DELETE FROM message_fts_rowid WHERE conversation_id = ? AND node_id IN ($placeholders)",
                args,
            )
        }
        insertNodes(target, conversationId, mutations)
    }

    fun replaceConversationInTransaction(conversation: Conversation) {
        val target = transactionDatabase()
        val id = conversation.id.toString()
        target.execSQL(
            "DELETE FROM message_fts WHERE rowid IN (SELECT fts_rowid FROM message_fts_rowid WHERE conversation_id = ?)",
            arrayOf(id),
        )
        target.execSQL("DELETE FROM message_fts_rowid WHERE conversation_id = ?", arrayOf(id))
        insertNodes(target, id, conversation.messageNodes.map { FtsNodeMutation(it.id.toString(), it.ftsMessages()) })
    }

    /** 仅用于全量清空后的重建：跳过删除步骤直接批量写入。 */
    fun insertConversationInTransaction(conversationId: String, nodes: List<MessageNode>) {
        val target = transactionDatabase()
        insertNodes(target, conversationId, nodes.map { FtsNodeMutation(it.id.toString(), it.ftsMessages()) })
    }

    fun deleteConversationInTransaction(conversationId: String) {
        val target = transactionDatabase()
        target.execSQL(
            "DELETE FROM message_fts WHERE rowid IN (SELECT fts_rowid FROM message_fts_rowid WHERE conversation_id = ?)",
            arrayOf(conversationId),
        )
        target.execSQL("DELETE FROM message_fts_rowid WHERE conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteAllInTransaction() {
        val target = transactionDatabase()
        target.execSQL("DELETE FROM message_fts")
        target.execSQL("DELETE FROM message_fts_rowid")
    }

    private fun insertNodes(
        target: SupportSQLiteDatabase,
        conversationId: String,
        mutations: List<FtsNodeMutation>,
    ) {
        if (mutations.none { it.messages.isNotEmpty() }) return
        target.compileStatement(
            "INSERT INTO message_fts(text, node_id, message_id, conversation_id) VALUES (?, ?, ?, ?)",
        ).use { ftsStatement ->
            target.compileStatement(
                "INSERT OR REPLACE INTO message_fts_rowid(fts_rowid, conversation_id, node_id) VALUES (?, ?, ?)",
            ).use { rowidStatement ->
                mutations.forEach { node ->
                    node.messages.forEach { message ->
                        ftsStatement.bindString(1, message.text)
                        ftsStatement.bindString(2, node.nodeId)
                        ftsStatement.bindString(3, message.messageId)
                        ftsStatement.bindString(4, conversationId)
                        val rowId = ftsStatement.executeInsert()
                        if (rowId != -1L) {
                            rowidStatement.bindLong(1, rowId)
                            rowidStatement.bindString(2, conversationId)
                            rowidStatement.bindString(3, node.nodeId)
                            rowidStatement.executeInsert()
                        }
                    }
                }
            }
        }
    }

    suspend fun search(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
    ): List<MessageSearchResult> = withContext(Dispatchers.IO) {
        val results = mutableListOf<MessageSearchResult>()
        val cursor = db.query(
            """
            SELECT message_fts.node_id, message_fts.message_id, message_fts.conversation_id,
                   c.title, c.update_at,
                   simple_snippet(message_fts, 0, '[', ']', '...', 30) AS snippet
            FROM message_fts
            JOIN conversationentity AS c ON c.id = message_fts.conversation_id
            WHERE message_fts.text MATCH jieba_query(?)
            ORDER BY ${sort.orderBy}
            LIMIT 50
            """.trimIndent(),
            arrayOf(keyword)
        )
        Log.i(TAG, "search: $keyword")
        cursor.use {
            while (it.moveToNext()) {
                results.add(
                    MessageSearchResult(
                        nodeId = it.getString(0),
                        messageId = it.getString(1),
                        conversationId = it.getString(2),
                        title = it.getString(3),
                        updateAt = Instant.ofEpochMilli(it.getLong(4)),
                        snippet = it.getString(5),
                    )
                )
            }
        }
        results
    }
}

internal fun UIMessage.extractFtsText(): String =
    parts.filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .take(10_000)
