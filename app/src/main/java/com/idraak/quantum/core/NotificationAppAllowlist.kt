package com.idraak.quantum.core

import android.content.Context
import com.idraak.quantum.IdraakDiagnostics

/**
 * Explicit per-app consent for notification memory.
 * An empty selection means no third-party notification content is stored.
 */
object NotificationAppAllowlist {
    private const val PREFERENCES = "idraak_notification_preferences"
    private const val KEY_ALLOWED_PACKAGES = "allowed_packages"

    fun selectedPackages(context: Context): Set<String> =
        context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getStringSet(KEY_ALLOWED_PACKAGES, emptySet())
            ?.toSet()
            ?: emptySet()

    fun setSelectedPackages(context: Context, packageNames: Set<String>): Boolean {
        val appContext = context.applicationContext
        val safePackages = packageNames
            .map { it.trim() }
            .filter { it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) }
            .toSet()
        return try {
            check(
                appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(KEY_ALLOWED_PACKAGES, safePackages)
                    .commit()
            ) { "Could not durably save notification app consent." }
            true
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                appContext,
                "notification.allowlist_save",
                error
            )
            false
        }
    }

    fun isAllowed(context: Context, packageName: String): Boolean =
        shouldCapture(packageName, context.packageName, selectedPackages(context))

    internal fun shouldCapture(
        packageName: String,
        ownPackageName: String,
        allowedPackages: Set<String>
    ): Boolean =
        packageName.isNotBlank() &&
            packageName != ownPackageName &&
            packageName in allowedPackages
}
