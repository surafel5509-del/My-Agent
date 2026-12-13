package com.myaiphone.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.myaiphone.app.ai.AiProvider
import com.myaiphone.app.ai.ModelInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

 data class Conversation(val id: Long, val title: String, val updatedAt: Long)
data class ChatMessage(
    val id: Long,
    val conversationId: Long,
    val role: String,
    val content: String,
    val createdAt: Long,
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val toolName: String? = null
)
data class ActionRecord(val id: Long, val tool: String, val summary: String, val result: String, val createdAt: Long)

/** Private on-device SQLite store. No database server, analytics, or sync is used. */
class LocalDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    "my_ai_phone_local.db",
    null,
    DATABASE_VERSION
) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE conversations (
            _id INTEGER PRIMARY KEY AUTOINCREMENT,
            title TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        )""".trimIndent())
        db.execSQL("""CREATE TABLE messages (
            _id INTEGER PRIMARY KEY AUTOINCREMENT,
            conversation_id INTEGER NOT NULL,
            role TEXT NOT NULL,
            content TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            tool_calls_json TEXT,
            tool_call_id TEXT,
            tool_name TEXT,
            FOREIGN KEY(conversation_id) REFERENCES conversations(_id) ON DELETE CASCADE
        )""".trimIndent())
        db.execSQL("CREATE INDEX idx_messages_conversation_time ON messages(conversation_id, _id)")
        db.execSQL("""CREATE TABLE model_cache (
            provider TEXT NOT NULL,
            model_id TEXT NOT NULL,
            name TEXT NOT NULL,
            prompt_price TEXT,
            completion_price TEXT,
            context_length INTEGER,
            capabilities_json TEXT NOT NULL,
            raw_json TEXT NOT NULL,
            cached_at INTEGER NOT NULL,
            PRIMARY KEY(provider, model_id)
        )""".trimIndent())
        db.execSQL("""CREATE TABLE action_history (
            _id INTEGER PRIMARY KEY AUTOINCREMENT,
            conversation_id INTEGER,
            tool TEXT NOT NULL,
            summary TEXT NOT NULL,
            result TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            FOREIGN KEY(conversation_id) REFERENCES conversations(_id) ON DELETE CASCADE
        )""".trimIndent())
        db.execSQL("""CREATE TABLE agent_memory (
            conversation_id INTEGER PRIMARY KEY,
            content TEXT NOT NULL,
            updated_at INTEGER NOT NULL,
            FOREIGN KEY(conversation_id) REFERENCES conversations(_id) ON DELETE CASCADE
        )""".trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 is the first local schema. Future migrations must preserve user data.
    }

    @Synchronized
    fun createConversation(title: String = "New conversation"): Long {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", title.take(100))
            put("created_at", now)
            put("updated_at", now)
        }
        return writableDatabase.insertOrThrow("conversations", null, values)
    }

    @Synchronized
    fun ensureConversation(id: Long): Long {
        val found = readableDatabase.rawQuery("SELECT 1 FROM conversations WHERE _id=?", arrayOf(id.toString())).use { it.moveToFirst() }
        return if (found) id else createConversation()
    }

    @Synchronized
    fun conversations(search: String = ""): List<Conversation> {
        val query = search.trim()
        val cursor = if (query.isEmpty()) {
            readableDatabase.rawQuery("SELECT _id,title,updated_at FROM conversations ORDER BY updated_at DESC", null)
        } else {
            val like = "%$query%"
            readableDatabase.rawQuery(
                "SELECT DISTINCT c._id,c.title,c.updated_at FROM conversations c " +
                    "LEFT JOIN messages m ON m.conversation_id=c._id " +
                    "WHERE c.title LIKE ? OR m.content LIKE ? ORDER BY c.updated_at DESC",
                arrayOf(like, like)
            )
        }
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) add(Conversation(c.getLong(0), c.getString(1), c.getLong(2)))
            }
        }
    }

    @Synchronized
    fun renameConversation(id: Long, title: String) {
        val clean = title.trim().take(100).ifBlank { "New conversation" }
        writableDatabase.update("conversations", ContentValues().apply {
            put("title", clean)
            put("updated_at", System.currentTimeMillis())
        }, "_id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun deleteConversation(id: Long) {
        writableDatabase.delete("conversations", "_id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun deleteEverything() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("messages", null, null)
            db.delete("agent_memory", null, null)
            db.delete("action_history", null, null)
            db.delete("conversations", null, null)
            db.delete("model_cache", null, null)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    @Synchronized
    fun addMessage(
        conversationId: Long,
        role: String,
        content: String,
        toolCallsJson: String? = null,
        toolCallId: String? = null,
        toolName: String? = null
    ): Long {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("messages", null, ContentValues().apply {
                put("conversation_id", conversationId)
                put("role", role)
                put("content", content)
                put("created_at", now)
                put("tool_calls_json", toolCallsJson)
                put("tool_call_id", toolCallId)
                put("tool_name", toolName)
            })
            db.update("conversations", ContentValues().apply { put("updated_at", now) }, "_id=?", arrayOf(conversationId.toString()))
            if (role == "user") maybeSetTitle(db, conversationId, content)
            db.setTransactionSuccessful()
            return id
        } finally { db.endTransaction() }
    }

    @Synchronized
    fun messages(conversationId: Long, limit: Int = 200): List<ChatMessage> {
        val safeLimit = limit.coerceIn(1, 1000)
        val cursor = readableDatabase.rawQuery(
            "SELECT _id,conversation_id,role,content,created_at,tool_calls_json,tool_call_id,tool_name " +
                "FROM messages WHERE conversation_id=? ORDER BY _id DESC LIMIT ?",
            arrayOf(conversationId.toString(), safeLimit.toString())
        )
        return cursor.use { c ->
            val result = ArrayList<ChatMessage>()
            while (c.moveToNext()) {
                result.add(ChatMessage(
                    id = c.getLong(0), conversationId = c.getLong(1), role = c.getString(2),
                    content = c.getString(3), createdAt = c.getLong(4),
                    toolCallsJson = c.nullableString(5), toolCallId = c.nullableString(6), toolName = c.nullableString(7)
                ))
            }
            result.reverse()
            result
        }
    }

    @Synchronized
    fun clearModelCache() { writableDatabase.delete("model_cache", null, null) }

    @Synchronized
    fun saveModels(provider: AiProvider, models: List<ModelInfo>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("model_cache", "provider=?", arrayOf(provider.id))
            val now = System.currentTimeMillis()
            models.forEach { model ->
                val caps = JSONArray()
                model.capabilities.forEach(caps::put)
                db.insertOrThrow("model_cache", null, ContentValues().apply {
                    put("provider", provider.id)
                    put("model_id", model.id)
                    put("name", model.name)
                    put("prompt_price", model.promptPrice)
                    put("completion_price", model.completionPrice)
                    if (model.contextLength == null) putNull("context_length") else put("context_length", model.contextLength)
                    put("capabilities_json", caps.toString())
                    put("raw_json", model.rawJson)
                    put("cached_at", now)
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    @Synchronized
    fun cachedModels(provider: AiProvider): List<ModelInfo> {
        val cursor = readableDatabase.rawQuery(
            "SELECT model_id,name,prompt_price,completion_price,context_length,capabilities_json,raw_json " +
                "FROM model_cache WHERE provider=? ORDER BY name COLLATE NOCASE",
            arrayOf(provider.id)
        )
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val capabilities = ArrayList<String>()
                    try {
                        val array = JSONArray(c.getString(5))
                        for (i in 0 until array.length()) capabilities.add(array.optString(i))
                    } catch (_: Exception) { }
                    add(ModelInfo(
                        id = c.getString(0), name = c.getString(1),
                        promptPrice = c.nullableString(2), completionPrice = c.nullableString(3),
                        contextLength = if (c.isNull(4)) null else c.getInt(4),
                        capabilities = capabilities, rawJson = c.getString(6)
                    ))
                }
            }
        }
    }

    @Synchronized
    fun recordAction(conversationId: Long?, tool: String, summary: String, result: String) {
        writableDatabase.insert("action_history", null, ContentValues().apply {
            if (conversationId == null) putNull("conversation_id") else put("conversation_id", conversationId)
            put("tool", tool.take(80))
            put("summary", summary.take(300))
            put("result", result.take(1000))
            put("created_at", System.currentTimeMillis())
        })
    }

    @Synchronized
    fun recentActions(limit: Int = 30): List<ActionRecord> {
        val cursor = readableDatabase.rawQuery(
            "SELECT _id,tool,summary,result,created_at FROM action_history ORDER BY _id DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 100).toString())
        )
        return cursor.use { c ->
            buildList { while (c.moveToNext()) add(ActionRecord(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4))) }
        }
    }

    @Synchronized
    fun saveMemory(conversationId: Long, text: String) {
        writableDatabase.insertWithOnConflict("agent_memory", null, ContentValues().apply {
            put("conversation_id", conversationId)
            put("content", text.take(4000))
            put("updated_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun clearMemory(conversationId: Long) {
        writableDatabase.delete("agent_memory", "conversation_id=?", arrayOf(conversationId.toString()))
    }

    @Synchronized
    fun memory(conversationId: Long): String? {
        return readableDatabase.rawQuery("SELECT content FROM agent_memory WHERE conversation_id=?", arrayOf(conversationId.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    private fun maybeSetTitle(db: SQLiteDatabase, conversationId: Long, content: String) {
        val current = db.rawQuery("SELECT title FROM conversations WHERE _id=?", arrayOf(conversationId.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return
        if (current == "New conversation") {
            val title = content.replace(Regex("\\s+"), " ").trim().take(52).ifBlank { "New conversation" }
            db.update("conversations", ContentValues().apply { put("title", title) }, "_id=?", arrayOf(conversationId.toString()))
        }
    }

    private fun android.database.Cursor.nullableString(index: Int): String? = if (isNull(index)) null else getString(index)

    private companion object {
        const val DATABASE_VERSION = 1
    }
}
