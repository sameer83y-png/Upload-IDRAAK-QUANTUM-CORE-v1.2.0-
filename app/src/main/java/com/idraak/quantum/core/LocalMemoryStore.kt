package com.idraak.quantum.core

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.idraak.quantum.IdraakDiagnostics
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class MemoryRecord(
    val id: Long, val category: String, val content: String, val source: String,
    val createdAt: Long, val updatedAt: Long
)
data class MemoryCorrection(
    val id: Long, val previousValue: String, val correctedValue: String,
    val reason: String, val createdAt: Long
)

/**
 * Explicit local memory. Text fields are AES-256-GCM encrypted with an Android Keystore key.
 * Version-1 plaintext databases are migrated in SQLiteOpenHelper's upgrade transaction.
 * If migration or key access fails, the transaction is rolled back and the old database remains.
 */
class LocalMemoryStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    private val appContext = context.applicationContext

    private inline fun <T> withDatabaseDiagnostics(
        component: String, fallback: T, operation: () -> T
    ): T = try {
        operation()
    } catch (error: Exception) {
        IdraakDiagnostics.recordNonFatal(appContext, component, error)
        fallback
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE memories (
            id INTEGER PRIMARY KEY AUTOINCREMENT, category TEXT NOT NULL, content TEXT NOT NULL,
            source TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
        )""".trimIndent())
        db.execSQL("""CREATE TABLE corrections (
            id INTEGER PRIMARY KEY AUTOINCREMENT, previous_value TEXT NOT NULL,
            corrected_value TEXT NOT NULL, reason TEXT NOT NULL, created_at INTEGER NOT NULL
        )""".trimIndent())
        db.execSQL("CREATE INDEX memories_updated_idx ON memories(updated_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) migratePlaintextToEncrypted(db)
    }

    private fun migratePlaintextToEncrypted(db: SQLiteDatabase) {
        // SQLiteOpenHelper wraps onUpgrade in a transaction. Never catch-and-ignore here:
        // a failed encryption must abort the version bump and preserve all plaintext rows.
        val memoryRows = mutableListOf<Array<Any>>()
        db.rawQuery("SELECT id, category, content, source FROM memories", null).use { c ->
            while (c.moveToNext()) memoryRows += arrayOf(c.getLong(0), c.getString(1), c.getString(2), c.getString(3))
        }
        memoryRows.forEach { row ->
            val values = ContentValues().apply {
                put("category", encrypt(row[1] as String))
                put("content", encrypt(row[2] as String))
                put("source", encrypt(row[3] as String))
            }
            check(db.update("memories", values, "id = ?", arrayOf(row[0].toString())) == 1) {
                "Could not migrate a local memory row."
            }
        }
        val correctionRows = mutableListOf<Array<Any>>()
        db.rawQuery("SELECT id, previous_value, corrected_value, reason FROM corrections", null).use { c ->
            while (c.moveToNext()) correctionRows += arrayOf(c.getLong(0), c.getString(1), c.getString(2), c.getString(3))
        }
        correctionRows.forEach { row ->
            val values = ContentValues().apply {
                put("previous_value", encrypt(row[1] as String))
                put("corrected_value", encrypt(row[2] as String))
                put("reason", encrypt(row[3] as String))
            }
            check(db.update("corrections", values, "id = ?", arrayOf(row[0].toString())) == 1) {
                "Could not migrate a memory correction row."
            }
        }
    }

    fun remember(content: String, category: String = "general", source: String = "user"): Long {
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
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("category", encrypt(category.trim().lowercase().ifBlank { "general" }.take(40)))
            put("content", encrypt(clean))
            put("source", encrypt(source.trim().take(40)))
            put("created_at", now)
            put("updated_at", now)
        }
        return withDatabaseDiagnostics("memory.database_remember", -1L) {
            writableDatabase.insertOrThrow("memories", null, values)
        }
    }

    fun search(query: String, limit: Int = 50): List<MemoryRecord> {
        val clean = query.trim()
        val records = all(MAX_SCAN_ROWS)
        return if (clean.isEmpty()) records.take(limit.coerceIn(1, 100))
        else records.filter { it.content.contains(clean, ignoreCase = true) }.take(limit.coerceIn(1, 100))
    }

    fun all(limit: Int = 50): List<MemoryRecord> =
        readMemories(null, null, limit.coerceIn(1, MAX_SCAN_ROWS))

    fun byCategory(category: String, limit: Int = 50): List<MemoryRecord> {
        val clean = category.trim().lowercase().take(40)
        if (clean.isBlank()) return emptyList()
        return all(MAX_SCAN_ROWS).filter { it.category == clean }.take(limit.coerceIn(1, 100))
    }

    fun searchInCategory(category: String, query: String, limit: Int = 50): List<MemoryRecord> {
        val cleanCategory = category.trim().lowercase().take(40)
        val cleanQuery = query.trim()
        if (cleanCategory.isBlank() || cleanQuery.isBlank()) return emptyList()
        return all(MAX_SCAN_ROWS).filter {
            it.category == cleanCategory && it.content.contains(cleanQuery, ignoreCase = true)
        }.take(limit.coerceIn(1, 100))
    }

    fun forgetMatching(query: String): Int {
        val clean = query.trim()
        if (clean.isEmpty()) return 0
        return withDatabaseDiagnostics("memory.database_forget", 0) {
            val db = writableDatabase
            val ids = mutableListOf<Long>()
            db.rawQuery("SELECT id, content FROM memories", null).use { c ->
                while (c.moveToNext()) if (decrypt(c.getString(1)) == clean) ids += c.getLong(0)
            }
            var removed = 0
            db.beginTransaction()
            try {
                ids.forEach { removed += db.delete("memories", "id = ?", arrayOf(it.toString())) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            removed
        }
    }

    fun correct(previousValue: String, correctedValue: String, reason: String = "User correction"): Boolean {
        val previous = previousValue.trim()
        val corrected = correctedValue.trim()
        require(previous.isNotEmpty() && corrected.isNotEmpty()) { "Both values are required." }
        require(MemoryInputPolicy.isValidContentLength(previous.length) &&
            MemoryInputPolicy.isValidContentLength(corrected.length)) {
            "Memory values must be $MAX_CONTENT_LENGTH characters or fewer."
        }
        require(!containsCredentialMaterial(previous) && !containsCredentialMaterial(corrected) &&
            !containsCredentialMaterial(reason)) {
            "Credentials and authentication codes must not be stored in correction history."
        }
        return withDatabaseDiagnostics("memory.database_correct", false) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val correction = ContentValues().apply {
                    put("previous_value", encrypt(previous))
                    put("corrected_value", encrypt(corrected))
                    put("reason", encrypt(reason.take(200)))
                    put("created_at", System.currentTimeMillis())
                }
                db.insertOrThrow("corrections", null, correction)
                val matches = mutableListOf<Long>()
                db.rawQuery("SELECT id, content FROM memories", null).use { c ->
                    while (c.moveToNext()) if (decrypt(c.getString(1)) == previous) matches += c.getLong(0)
                }
                val now = System.currentTimeMillis()
                matches.forEach { id ->
                    db.update("memories", ContentValues().apply {
                        put("content", encrypt(corrected))
                        put("updated_at", now)
                    }, "id = ?", arrayOf(id.toString()))
                }
                val count = db.rawQuery("SELECT COUNT(*) FROM corrections", null).use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                }
                if (MemoryRetentionPolicy.shouldPrune(count)) {
                    db.execSQL("DELETE FROM corrections WHERE id NOT IN " +
                        "(SELECT id FROM corrections ORDER BY id DESC LIMIT ${MemoryRetentionPolicy.MAX_CORRECTIONS})")
                }
                db.setTransactionSuccessful()
                matches.isNotEmpty()
            } finally { db.endTransaction() }
        }
    }

    fun correctionHistory(limit: Int = 50): List<MemoryCorrection> =
        withDatabaseDiagnostics("memory.database_correction_history", emptyList()) {
            val items = mutableListOf<MemoryCorrection>()
            readableDatabase.rawQuery(
                "SELECT id, previous_value, corrected_value, reason, created_at FROM corrections ORDER BY id DESC LIMIT ?",
                arrayOf(limit.coerceIn(1, 100).toString())
            ).use { c ->
                while (c.moveToNext()) items += MemoryCorrection(
                    c.getLong(0), decrypt(c.getString(1)), decrypt(c.getString(2)),
                    decrypt(c.getString(3)), c.getLong(4)
                )
            }
            items
        }

    private fun readMemories(selection: String?, selectionArgs: Array<String>?, limit: Int): List<MemoryRecord> =
        withDatabaseDiagnostics("memory.database_read", emptyList()) {
            val result = mutableListOf<MemoryRecord>()
            readableDatabase.query(
                "memories",
                arrayOf("id", "category", "content", "source", "created_at", "updated_at"),
                selection, selectionArgs, null, null, "updated_at DESC", limit.toString()
            ).use { c ->
                while (c.moveToNext()) result += MemoryRecord(
                    c.getLong(0), decrypt(c.getString(1)), decrypt(c.getString(2)),
                    decrypt(c.getString(3)), c.getLong(4), c.getLong(5)
                )
            }
            result
        }

    private fun encrypt(plainText: String): String {
        // Always encrypt caller-provided text. A plaintext value beginning with the
        // storage marker must not bypass encryption or later be misread as ciphertext.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        return ENCRYPTED_PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        if (!value.startsWith(ENCRYPTED_PREFIX)) return value // legacy plaintext during migration/recovery
        val payload = Base64.decode(value.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
        require(payload.size > GCM_IV_BYTES) { "Encrypted memory record is malformed." }
        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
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
        private const val DATABASE_VERSION = 2
        private const val MAX_CONTENT_LENGTH = 2000
        private const val MAX_SCAN_ROWS = 1000
        private const val ENCRYPTED_PREFIX = "enc:v1:"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "idraak_local_memory_aes_v1"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
