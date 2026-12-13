package com.idraak.quantum.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class NotificationEvent(
    val id: Long,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val body: String,
    val postedAt: Long
)

/**
 * Local-only notification ledger.
 *
 * User-visible notification fields are encrypted with an Android Keystore AES-GCM key.
 * Version-2 plaintext rows are migrated inside SQLiteOpenHelper's upgrade transaction.
 * A failed migration is allowed to abort the upgrade; it must never silently discard rows.
 */
class NotificationEventStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE notification_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package_name TEXT NOT NULL,
                app_label TEXT NOT NULL,
                title TEXT NOT NULL,
                body TEXT NOT NULL,
                posted_at INTEGER NOT NULL,
                announced INTEGER NOT NULL DEFAULT 0,
                notification_key TEXT
            )""".trimIndent()
        )
        db.execSQL(
            "CREATE INDEX notification_events_time_idx ON notification_events(posted_at DESC)"
        )
        db.execSQL(
            "CREATE UNIQUE INDEX notification_events_key_idx " +
                "ON notification_events(notification_key) WHERE notification_key IS NOT NULL"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                "ALTER TABLE notification_events ADD COLUMN announced INTEGER NOT NULL DEFAULT 0"
            )
        }
        if (oldVersion < 3) {
            migratePlaintextRows(db)
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE notification_events ADD COLUMN notification_key TEXT")
            db.execSQL(
                "CREATE UNIQUE INDEX notification_events_key_idx " +
                    "ON notification_events(notification_key) WHERE notification_key IS NOT NULL"
            )
        }
    }

    /**
     * SQLiteOpenHelper runs onUpgrade transactionally. Do not catch encryption or update
     * failures here: throwing rolls back the schema/data migration and version change.
     */
    private fun migratePlaintextRows(db: SQLiteDatabase) {
        val rows = mutableListOf<Array<Any>>()
        db.rawQuery(
            "SELECT id, package_name, app_label, title, body FROM notification_events",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows += arrayOf(
                    cursor.getLong(0),
                    cursor.getString(1),
                    cursor.getString(2),
                    cursor.getString(3),
                    cursor.getString(4)
                )
            }
        }

        rows.forEach { row ->
            val values = ContentValues().apply {
                put("package_name", encrypt(row[1] as String))
                put("app_label", encrypt(row[2] as String))
                put("title", encrypt(row[3] as String))
                put("body", encrypt(row[4] as String))
            }
            check(
                db.update(
                    "notification_events",
                    values,
                    "id = ?",
                    arrayOf(row[0].toString())
                ) == 1
            ) {
                "Could not migrate a notification history row."
            }
        }
    }

    fun record(
        packageName: String,
        appLabel: String,
        title: String,
        body: String,
        postedAt: Long,
        notificationKey: String? = null
    ): Long {
        require(packageName.isNotBlank()) { "Notification package name cannot be empty." }
        require(postedAt > 0L) { "Notification timestamp must be positive." }

        val safeKey = notificationKey?.take(MAX_NOTIFICATION_KEY_LENGTH)?.takeIf { it.isNotBlank() }
        val safeTitle = NotificationPrivacyPolicy.sanitize(title)
        val safeBody = if (body.isBlank()) "" else NotificationPrivacyPolicy.sanitize(body)

        // A notification update can replace previously safe text with sensitive or empty
        // content. Remove its older snapshot so it cannot later be read or announced.
        if (safeTitle == null || safeBody == null ||
            (safeTitle.isBlank() && safeBody.isBlank())
        ) {
            removeNotificationKey(safeKey)
            return -1L
        }

        val values = ContentValues().apply {
            put("package_name", encrypt(packageName.take(MAX_PACKAGE_LENGTH)))
            put("app_label", encrypt(appLabel.take(MAX_LABEL_LENGTH)))
            put("title", encrypt(safeTitle))
            put("body", encrypt(safeBody))
            put("posted_at", postedAt)
            put("announced", 0)
        }
        safeKey?.let { values.put("notification_key", it) }

        val db = writableDatabase
        db.beginTransaction()
        return try {
            val existing = safeKey?.let { key ->
                db.query(
                    "notification_events",
                    arrayOf("id", "title", "body"),
                    "notification_key = ?",
                    arrayOf(key),
                    null,
                    null,
                    null,
                    "1"
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        Triple(
                            cursor.getLong(0),
                            decrypt(cursor.getString(1)),
                            decrypt(cursor.getString(2))
                        )
                    } else null
                }
            }
            val id = if (existing == null) {
                db.insertOrThrow("notification_events", null, values)
            } else {
                // NotificationListenerService reports updates under the same StatusBar key.
                // Keep the announcement state unless user-visible text actually changed.
                val changed = existing.second != safeTitle || existing.third != safeBody
                if (!changed) values.remove("announced")
                db.update(
                    "notification_events",
                    values,
                    "id = ?",
                    arrayOf(existing.first.toString())
                )
                existing.first
            }
            prune(db)
            db.setTransactionSuccessful()
            id
        } finally {
            db.endTransaction()
        }
    }

    fun discardNotification(notificationKey: String?) {
        removeNotificationKey(
            notificationKey?.take(MAX_NOTIFICATION_KEY_LENGTH)?.takeIf { it.isNotBlank() }
        )
    }

    private fun removeNotificationKey(notificationKey: String?) {
        if (notificationKey == null) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                "notification_events",
                "notification_key = ?",
                arrayOf(notificationKey)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun recent(limit: Int = 30): List<NotificationEvent> =
        readEvents("1", emptyArray(), limit)

    fun pending(limit: Int = 8): List<NotificationEvent> =
        readEvents("announced = 0", emptyArray(), limit)

    fun markAnnounced(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        val safeIds = ids.distinct().filter { it > 0L }.take(MAX_MARK_BATCH)
        if (safeIds.isEmpty()) return 0

        val values = ContentValues().apply { put("announced", 1) }
        val placeholders = safeIds.joinToString(",") { "?" }
        return writableDatabase.update(
            "notification_events",
            values,
            "id IN ($placeholders)",
            safeIds.map { it.toString() }.toTypedArray()
        )
    }

    fun clearAll(): Int =
        writableDatabase.delete("notification_events", null, null)

    /**
     * Revoking an app from the allowlist also erases its previously captured history.
     * Package names are encrypted, so matching is performed after decryption in one
     * transaction. A key/decryption failure aborts the operation instead of partially
     * applying a privacy revocation.
     */
    fun removePackages(packageNames: Set<String>): Int {
        val revoked = packageNames.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (revoked.isEmpty()) return 0

        val db = writableDatabase
        db.beginTransaction()
        return try {
            val ids = mutableListOf<Long>()
            db.rawQuery(
                "SELECT id, package_name FROM notification_events",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    if (decrypt(cursor.getString(1)) in revoked) {
                        ids += cursor.getLong(0)
                    }
                }
            }
            var removed = 0
            ids.forEach { id ->
                removed += db.delete(
                    "notification_events",
                    "id = ?",
                    arrayOf(id.toString())
                )
            }
            db.setTransactionSuccessful()
            removed
        } finally {
            db.endTransaction()
        }
    }

    private fun readEvents(
        selection: String,
        args: Array<String>,
        limit: Int
    ): List<NotificationEvent> {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            // Prune on reads too, so expired pending notifications cannot be announced.
            prune(db)
            val events = mutableListOf<NotificationEvent>()
            db.query(
                "notification_events",
                arrayOf(
                    "id",
                    "package_name",
                    "app_label",
                    "title",
                    "body",
                    "posted_at"
                ),
                selection,
                args,
                null,
                null,
                "posted_at DESC, id DESC",
                limit.coerceIn(1, MAX_READ_LIMIT).toString()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    events += NotificationEvent(
                        cursor.getLong(0),
                        decrypt(cursor.getString(1)),
                        decrypt(cursor.getString(2)),
                        decrypt(cursor.getString(3)),
                        decrypt(cursor.getString(4)),
                        cursor.getLong(5)
                    )
                }
            }
            db.setTransactionSuccessful()
            events
        } finally {
            db.endTransaction()
        }
    }

    private fun prune(db: SQLiteDatabase) {
        val cutoff = System.currentTimeMillis() - RETENTION_MILLIS
        db.delete(
            "notification_events",
            "posted_at < ?",
            arrayOf(cutoff.toString())
        )
        db.execSQL(
            "DELETE FROM notification_events WHERE id NOT IN " +
                "(SELECT id FROM notification_events " +
                "ORDER BY posted_at DESC, id DESC LIMIT $MAX_ENTRIES)"
        )
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        return ENCRYPTED_PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    private fun decrypt(storedValue: String): String {
        // Kept for defensive compatibility if a partially migrated/legacy row is encountered.
        // Normal version-3 rows and successfully migrated rows always carry the prefix.
        if (!storedValue.startsWith(ENCRYPTED_PREFIX)) return storedValue

        val payload = Base64.decode(
            storedValue.removePrefix(ENCRYPTED_PREFIX),
            Base64.NO_WRAP
        )
        require(payload.size > GCM_IV_BYTES + GCM_TAG_BYTES) {
            "Encrypted notification record is malformed."
        }

        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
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
        private const val DATABASE_NAME = "idraak_notification_history.db"
        private const val DATABASE_VERSION = 4
        private const val ENCRYPTED_PREFIX = "enc:v1:"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "idraak_notification_history_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
        private const val MAX_ENTRIES = 500
        private const val MAX_READ_LIMIT = 100
        private const val MAX_MARK_BATCH = 500
        private const val MAX_PACKAGE_LENGTH = 180
        private const val MAX_LABEL_LENGTH = 100
        private const val MAX_NOTIFICATION_KEY_LENGTH = 512
        private const val RETENTION_MILLIS = 30L * 24L * 60L * 60L * 1000L
    }
}
