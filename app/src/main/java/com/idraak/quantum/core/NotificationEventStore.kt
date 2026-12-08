package com.idraak.quantum.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class NotificationEvent(
    val id: Long,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val body: String,
    val postedAt: Long
)

/** Local-only notification ledger with bounded retention and credential filtering. */
class NotificationEventStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "idraak_notification_history.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE notification_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package_name TEXT NOT NULL,
                app_label TEXT NOT NULL,
                title TEXT NOT NULL,
                body TEXT NOT NULL,
                posted_at INTEGER NOT NULL,
                announced INTEGER NOT NULL DEFAULT 0
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX notification_events_time_idx ON notification_events(posted_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE notification_events ADD COLUMN announced INTEGER NOT NULL DEFAULT 0")
        }
    }

    fun record(
        packageName: String,
        appLabel: String,
        title: String,
        body: String,
        postedAt: Long
    ): Long {
        val safeTitle = NotificationPrivacyPolicy.sanitize(title) ?: return -1L
        val safeBody = if (body.isBlank()) "" else NotificationPrivacyPolicy.sanitize(body) ?: return -1L
        val values = ContentValues().apply {
            put("package_name", packageName.take(180))
            put("app_label", appLabel.take(100))
            put("title", safeTitle)
            put("body", safeBody)
            put("posted_at", postedAt)
            put("announced", 0)
        }
        val id = writableDatabase.insert("notification_events", null, values)
        prune(writableDatabase)
        return id
    }

    fun recent(limit: Int = 30): List<NotificationEvent> =
        readEvents("1", emptyArray(), limit)

    fun pending(limit: Int = 8): List<NotificationEvent> =
        readEvents("announced = 0", emptyArray(), limit)

    fun markAnnounced(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        val values = ContentValues().apply { put("announced", 1) }
        return writableDatabase.update(
            "notification_events",
            values,
            "id IN (" + ids.joinToString(",") { "?" } + ")",
            ids.map { it.toString() }.toTypedArray()
        )
    }

    fun clearAll(): Int = writableDatabase.delete("notification_events", null, null)

    private fun readEvents(selection: String, args: Array<String>, limit: Int): List<NotificationEvent> {
        // Retention must also run on reads: otherwise an old pending notification
        // could remain stored and be announced long after the 30-day limit when
        // no newer notification arrives to trigger record()'s pruning pass.
        prune(writableDatabase)
        val events = mutableListOf<NotificationEvent>()
        readableDatabase.query(
            "notification_events",
            arrayOf("id", "package_name", "app_label", "title", "body", "posted_at"),
            selection,
            args,
            null,
            null,
            "posted_at DESC, id DESC",
            limit.coerceIn(1, 100).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                events += NotificationEvent(
                    cursor.getLong(0),
                    cursor.getString(1),
                    cursor.getString(2),
                    cursor.getString(3),
                    cursor.getString(4),
                    cursor.getLong(5)
                )
            }
        }
        return events
    }

    private fun prune(db: SQLiteDatabase) {
        val cutoff = System.currentTimeMillis() - RETENTION_MILLIS
        db.delete("notification_events", "posted_at < ?", arrayOf(cutoff.toString()))
        db.execSQL(
            "DELETE FROM notification_events WHERE id NOT IN " +
                "(SELECT id FROM notification_events ORDER BY posted_at DESC, id DESC LIMIT " +
                MAX_ENTRIES + ")"
        )
    }

    companion object {
        private const val MAX_ENTRIES = 500
        private const val RETENTION_MILLIS = 30L * 24L * 60L * 60L * 1000L
    }
}
