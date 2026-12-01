package com.idraak.quantum.core

import android.content.Context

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

    fun setSelectedPackages(context: Context, packageNames: Set<String>) {
        val safePackages = packageNames
            .map { it.trim() }
            .filter { it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) }
            .toSet()
        context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_ALLOWED_PACKAGES, safePackages)
            .apply()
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
