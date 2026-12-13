package com.idraak.quantum.core

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.Notification
import com.idraak.quantum.IdraakDiagnostics

/** Opt-in notification capture; Android binds only after the user grants access. */
class IdraakNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        IdraakDiagnostics.recordEvent(applicationContext, "notification_listener_connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        IdraakDiagnostics.recordEvent(applicationContext, "notification_listener_disconnected")
        // Android 7.0+ supports an explicit rebind request after a system disconnect.
        // Android still decides whether and when the listener can be rebound; this
        // does not bypass a user-revoked Notification Access grant.
        try {
            requestRebind(android.content.ComponentName(
                applicationContext,
                IdraakNotificationListenerService::class.java
            ))
        } catch (error: SecurityException) {
            IdraakDiagnostics.recordEvent(applicationContext, "notification_listener_rebind_not_authorized")
        } catch (error: IllegalArgumentException) {
            IdraakDiagnostics.recordEvent(applicationContext, "notification_listener_rebind_unavailable")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        if (!NotificationAppAllowlist.isAllowed(applicationContext, sbn.packageName)) return
        try {
            val notification = sbn.notification ?: return
            val store = NotificationEventStore(applicationContext)
            try {
                val flags = notification.flags
                if ((flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
                    (flags and Notification.FLAG_GROUP_SUMMARY) != 0
                ) {
                    store.discardNotification(sbn.key)
                    return
                }
                val extras = notification.extras
                val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val body = sequenceOf(
                    extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
                    extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
                // Pass empty updates through so the store can erase a stale prior snapshot.
                val appLabel = try {
                    val info = packageManager.getApplicationInfo(sbn.packageName, 0)
                    packageManager.getApplicationLabel(info).toString()
                } catch (_: Exception) {
                    sbn.packageName
                }
                store.record(
                    packageName = sbn.packageName,
                    appLabel = appLabel,
                    title = title,
                    body = body,
                    postedAt = sbn.postTime,
                    notificationKey = sbn.key
                )
            } finally {
                // NotificationListenerService can receive frequent updates; do not
                // retain a separate SQLiteOpenHelper/database handle per notification.
                store.close()
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "notification.capture", error)
        }
    }
}
