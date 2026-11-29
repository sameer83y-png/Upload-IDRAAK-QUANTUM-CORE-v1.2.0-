package com.idraak.quantum.core

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.idraak.quantum.IdraakDiagnostics

data class ConversationEntry(
    val id: Long,
    val role: String,
    val message: String,
    val createdAt: Long
)

/** Local conversation history. Entries remain on this device only. */
class ConversationHistoryStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "idraak_conversation_history.db", null, 1) {

    private val appContext = context.applicationContext

    private inline fun <T> withDatabaseDiagnostics(
        component: String,
        fallback: T,
        operation: () -> T
    ): T = try {
        operation()
    } catch (error: SQLException) {
        IdraakDiagnostics.recordNonFatal(appContext, component, error)
        fallback
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE conversation_entries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                message TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX conversation_created_idx ON conversation_entries(created_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun add(role: String, message: String) {
        val clean = message.trim()
        if (clean.isEmpty() || LocalMemoryStore.containsCredentialMaterial(clean)) return
        val values = ContentValues().apply {
            put("role", role.take(20))
            put("message", clean.take(8000))
            put("created_at", System.currentTimeMillis())
        }
        withDatabaseDiagnostics("history.database_add", Unit) {
            val db = writableDatabase
            val insertedId = db.insert("conversation_entries", null, values)
            if (insertedId == -1L) {
                throw SQLException("Conversation history insert failed")
            }
            // Keep history bounded so long-running voice use cannot grow the database forever.
            db.execSQL(
                "DELETE FROM conversation_entries WHERE id NOT IN " +
                    "(SELECT id FROM conversation_entries ORDER BY id DESC LIMIT 300)"
            )
        }
    }

    fun recent(limit: Int = 100): List<ConversationEntry> {
        return withDatabaseDiagnostics("history.database_read", emptyList()) {
            val entries = mutableListOf<ConversationEntry>()
            readableDatabase.query(
                "conversation_entries",
                arrayOf("id", "role", "message", "created_at"),
                null, null, null, null, "id DESC", limit.coerceIn(1, 300).toString()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    entries += ConversationEntry(
                        cursor.getLong(0), cursor.getString(1),
                        cursor.getString(2), cursor.getLong(3)
                    )
                }
            }
            entries
        }
    }
}
