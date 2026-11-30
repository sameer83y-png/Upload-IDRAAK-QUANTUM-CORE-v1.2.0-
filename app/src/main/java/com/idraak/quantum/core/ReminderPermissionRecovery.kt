package com.idraak.quantum.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.idraak.quantum.IdraakDiagnostics

/** Re-arms reminders only when Android allows this app to post notifications. */
object ReminderPermissionRecovery {
    fun shouldRestore(apiLevel: Int, notificationsGranted: Boolean): Boolean =
        apiLevel < 33 || notificationsGranted

    fun restorePendingIfAllowed(context: Context): Boolean {
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!shouldRestore(Build.VERSION.SDK_INT, notificationsGranted)) return false
        return try {
            ReminderReceiver.restorePending(context)
            true
        } catch (error: Exception) {
            // Recovery is called from lifecycle and boot paths; a storage/alarm failure
            // must be reported without crashing the dashboard or receiver.
            IdraakDiagnostics.recordNonFatal(
                context.applicationContext,
                "reminders.permission_recovery",
                error
            )
            false
        }
    }
}
