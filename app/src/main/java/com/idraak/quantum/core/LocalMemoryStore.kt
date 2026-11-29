package com.idraak.quantum.core

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.idraak.quantum.IdraakDiagnostics

data class MemoryRecord(
    val id: Long,
    val category: String,
    val content: String,
    val source: String,
    val createdAt: Long,
    val updatedAt: Long
)

data class MemoryCorrection(
    val id: Long,
    val previousValue: String,
    val correctedValue: String,
    val reason: String,
    val createdAt: Long
)

/**
 * Explicit, local-only memory storage.
 * Nothing is stored unless a caller invokes remember() after an explicit user request.
 * Credentials and secrets should never be passed to this store.
 */
class LocalMemoryStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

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
            """CREATE TABLE memories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                category TEXT NOT NULL,
                content TEXT NOT NULL,
                source TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE corrections (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                previous_value TEXT NOT NULL,
                corrected_value TEXT NOT NULL,
                reason TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX memories_content_idx ON memories(content)")
        db.execSQL("CREATE INDEX memories_category_idx ON memories(category)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future schema migrations will be added here without deleting user memories.
    }

    fun remember(content: String, category: String = "general", source: String = "user") : Long {
        val clean = content.trim()
        require(clean.isNotEmpty()) { "Memory cannot be empty." }
        require(MemoryInputPolicy.isValidContentLength(clean.length)) {
            "Memory must be $MAX_CONTENT_LENGTH characters or fewer."
        }
        require(!containsCredentialMaterial(clean)) {
            "Passwords, PINs, one-time codes, API keys, and access tokens must not be stored in memory."
        }
        require(isSafeMetadata(category, source)) {
            "Credentials and authentication codes must not be stored in memory metadata."
        }
        val cleanCategory = category.trim().lowercase().ifBlank { "general" }.take(40)
        val cleanSource = source.trim().take(40)
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("category", cleanCategory)
            put("content", clean)
            put("source", cleanSource)
            put("created_at", now)
            put("updated_at", now)
        }
        return withDatabaseDiagnostics("memory.database_remember", -1L) {
            writableDatabase.insertOrThrow("memories", null, values)
        }
    }

    fun search(query: String, limit: Int = 50): List<MemoryRecord> {
        val clean = query.trim()
        if (clean.isEmpty()) return all(limit)
        val escaped = clean.replace("%", "\\%").replace("_", "\\_")
        return readMemories(
            "content LIKE ? ESCAPE '\\'",
            arrayOf("%$escaped%"),
            limit.coerceIn(1, 100)
        )
    }

    fun all(limit: Int = 50): List<MemoryRecord> =
        readMemories(null, null, limit.coerceIn(1, 100))

    fun byCategory(category: String, limit: Int = 50): List<MemoryRecord> {
        val clean = category.trim().lowercase().take(40)
        if (clean.isBlank()) return emptyList()
        return readMemories(
            "category = ?",
            arrayOf(clean),
            limit.coerceIn(1, 100)
        )
    }

    fun searchInCategory(category: String, query: String, limit: Int = 50): List<MemoryRecord> {
        val cleanCategory = category.trim().lowercase().take(40)
        val cleanQuery = query.trim()
        if (cleanCategory.isBlank() || cleanQuery.isBlank()) return emptyList()
        val escaped = cleanQuery.replace("%", "\\%").replace("_", "\\_")
        return readMemories(
            "category = ? AND content LIKE ? ESCAPE '\\'",
            arrayOf(cleanCategory, "%$escaped%"),
            limit.coerceIn(1, 100)
        )
    }

    fun forgetMatching(query: String): Int {
        val clean = query.trim()
        if (clean.isEmpty()) return 0
        return withDatabaseDiagnostics("memory.database_forget", 0) {
            writableDatabase.delete("memories", "content = ?", arrayOf(clean))
        }
    }

    fun correct(previousValue: String, correctedValue: String, reason: String = "User correction"): Boolean {
        val previous = previousValue.trim()
        val corrected = correctedValue.trim()
        require(previous.isNotEmpty() && corrected.isNotEmpty()) { "Both values are required." }
        require(MemoryInputPolicy.isValidContentLength(previous.length)) {
            "Previous memory must be $MAX_CONTENT_LENGTH characters or fewer."
        }
        require(MemoryInputPolicy.isValidContentLength(corrected.length)) {
            "Corrected memory must be $MAX_CONTENT_LENGTH characters or fewer."
        }
        require(
            !containsCredentialMaterial(previous) &&
                !containsCredentialMaterial(corrected) &&
                !containsCredentialMaterial(reason)
        ) {
            "Credentials and authentication codes must not be stored in correction history."
        }

        return withDatabaseDiagnostics("memory.database_correct", false) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val correction = ContentValues().apply {
                put("previous_value", previous)
                put("corrected_value", corrected)
                put("reason", reason.take(200))
                put("created_at", now)
            }
            db.insertOrThrow("corrections", null, correction)
            val correctionCount = db.rawQuery("SELECT COUNT(*) FROM corrections", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            if (MemoryRetentionPolicy.shouldPrune(correctionCount)) {
                db.execSQL(
                    "DELETE FROM corrections WHERE id NOT IN " +
                        "(SELECT id FROM corrections ORDER BY id DESC LIMIT ${MemoryRetentionPolicy.MAX_CORRECTIONS})"
                )
            }

            val update = ContentValues().apply {
                put("content", corrected)
                put("updated_at", now)
            }
            val changed = db.update("memories", update, "content = ?", arrayOf(previous)) > 0
            db.setTransactionSuccessful()
            changed
        } finally {
            db.endTransaction()
        }
        }
    }

    fun correctionHistory(limit: Int = 50): List<MemoryCorrection> {
        return withDatabaseDiagnostics("memory.database_correction_history", emptyList()) {
            val items = mutableListOf<MemoryCorrection>()
            readableDatabase.rawQuery(
                "SELECT id, previous_value, corrected_value, reason, created_at FROM corrections ORDER BY id DESC LIMIT ?",
                arrayOf(limit.coerceIn(1, 100).toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    items += MemoryCorrection(
                        id = cursor.getLong(0),
                        previousValue = cursor.getString(1),
                        correctedValue = cursor.getString(2),
                        reason = cursor.getString(3),
                        createdAt = cursor.getLong(4)
                    )
                }
            }
            items
        }
    }

    private fun readMemories(
        selection: String?,
        selectionArgs: Array<String>?,
        limit: Int
    ): List<MemoryRecord> {
        return withDatabaseDiagnostics("memory.database_read", emptyList()) {
            val items = mutableListOf<MemoryRecord>()
            readableDatabase.query(
                "memories",
                arrayOf("id", "category", "content", "source", "created_at", "updated_at"),
                selection,
                selectionArgs,
                null,
                null,
                "updated_at DESC",
                limit.toString()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    items += MemoryRecord(
                        id = cursor.getLong(0),
                        category = cursor.getString(1),
                        content = cursor.getString(2),
                        source = cursor.getString(3),
                        createdAt = cursor.getLong(4),
                        updatedAt = cursor.getLong(5)
                    )
                }
            }
            items
        }
    }

    companion object {
        private val CREDENTIAL_ASSIGNMENT = Regex(
            """\b(password|passcode|pin|otp|one[- ]time code|verification code|api[- ]?key|access token|refresh token|secret key|private key)\b\s*(?:is|:|=|->)\s*\S+""",
            RegexOption.IGNORE_CASE
        )
        private val CODE_ASSIGNMENT = Regex(
            """\b(password|passcode|pin|otp|one[- ]time code|verification code)\s+\d{4,8}\b""",
            RegexOption.IGNORE_CASE
        )
        private val TOKEN_ASSIGNMENT = Regex(
            """\b(api[- ]?key|access token|refresh token|secret key|private key)\s+[A-Za-z0-9_-]{12,}\b""",
            RegexOption.IGNORE_CASE
        )
        private val LOCALIZED_CREDENTIAL_ASSIGNMENT = Regex(
            """(?:پاس\s*ورڈ|پاسورڈ|پن|او\s*ٹی\s*پی|اوٹیپی|تصدیقی\s*کوڈ|خفیہ\s*کلید|رسائی\s*ٹوکن|पासवर्ड|पिन|ओटीपी|सत्यापन\s*कोड|गुप्त\s*कुंजी|एक्सेस\s*टोकन)\s*(?:ہے|है|:|=|->)\s*\S+""",
            RegexOption.IGNORE_CASE
        )
        private val LOCALIZED_CODE_ASSIGNMENT = Regex(
            """(?:پاس\s*ورڈ|پاسورڈ|پن|او\s*ٹی\s*پی|اوٹیپی|تصدیقی\s*کوڈ|पासवर्ड|पिन|ओटीपी|सत्यापन\s*कोड)\s*[:=]?\s*\p{Nd}{4,8}(?!\p{Nd})""",
            RegexOption.IGNORE_CASE
        )
        private val TOKEN_PATTERN = Regex(
            """\b(?:sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,})\b"""
        )

        internal fun isSafeMetadata(category: String, source: String): Boolean =
            !containsCredentialMaterial(category) && !containsCredentialMaterial(source)

        internal fun containsCredentialMaterial(value: String): Boolean =
            CREDENTIAL_ASSIGNMENT.containsMatchIn(value) ||
                CODE_ASSIGNMENT.containsMatchIn(value) ||
                LOCALIZED_CREDENTIAL_ASSIGNMENT.containsMatchIn(value) ||
                LOCALIZED_CODE_ASSIGNMENT.containsMatchIn(value) ||
                TOKEN_ASSIGNMENT.containsMatchIn(value) ||
                TOKEN_PATTERN.containsMatchIn(value)

        private const val DATABASE_NAME = "idraak_local_memory.db"
        private const val DATABASE_VERSION = 1
        private const val MAX_CONTENT_LENGTH = 2000
    }
}
