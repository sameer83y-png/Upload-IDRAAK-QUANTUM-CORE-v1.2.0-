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

data class ConversationEntry(
    val id: Long,
    val role: String,
    val message: String,
    val createdAt: Long
)

/** Local conversation history. Entries remain on this device only. */
class ConversationHistoryStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "idraak_conversation_history.db", null, DATABASE_VERSION) {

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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) migratePlaintextRows(db)
    }

    /** SQLiteOpenHelper runs upgrades transactionally; a failed encryption aborts migration. */
    private fun migratePlaintextRows(db: SQLiteDatabase) {
        val rows = mutableListOf<Triple<Long, String, String>>()
        db.rawQuery("SELECT id, role, message FROM conversation_entries", null).use { cursor ->
            while (cursor.moveToNext()) rows += Triple(cursor.getLong(0), cursor.getString(1), cursor.getString(2))
        }
        rows.forEach { (id, role, message) ->
            val values = ContentValues().apply {
                put("role", encrypt(role))
                put("message", encrypt(message))
            }
            check(db.update("conversation_entries", values, "id = ?", arrayOf(id.toString())) == 1) {
                "Could not migrate a conversation history row."
            }
        }
    }

    fun add(role: String, message: String) {
        val clean = message.trim()
        if (clean.isEmpty() || LocalMemoryStore.containsCredentialMaterial(clean)) return
        val values = ContentValues().apply {
            put("role", encrypt(role.take(20)))
            put("message", encrypt(clean.take(8000)))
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
                        cursor.getLong(0), decrypt(cursor.getString(1)),
                        decrypt(cursor.getString(2)), cursor.getLong(3)
                    )
                }
            }
            entries
        }
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return ENCRYPTED_PREFIX + Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(storedValue: String): String {
        if (!storedValue.startsWith(ENCRYPTED_PREFIX)) return storedValue
        val payload = Base64.decode(storedValue.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
        require(payload.size > GCM_IV_BYTES + GCM_TAG_BYTES) {
            "Encrypted conversation history row is malformed."
        }
        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val DATABASE_VERSION = 2
        private const val ENCRYPTED_PREFIX = "enc:v1:"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "idraak_conversation_history_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
    }


}
