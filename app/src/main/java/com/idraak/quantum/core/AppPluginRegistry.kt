package com.idraak.quantum.core

import com.idraak.quantum.IdraakDiagnostics
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * User-approved, allow-listed app connections.
 * This registry never loads executable code from another application.
 */
object AppPluginRegistry {
    private const val PREFS_NAME = "idraak_plugin_registry"
    private const val KEY_CONNECTED_PACKAGES = "connected_packages"

    fun connectedPackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        return try {
            val preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = preferences.getStringSet(KEY_CONNECTED_PACKAGES, emptySet())
                ?.toSet() ?: emptySet()
            if (saved.isEmpty()) return emptySet()

            // A removed app must not silently regain its old connection if it is
            // installed again later. Keep only packages currently installed.
            val installed = saved.filterTo(mutableSetOf()) { packageName ->
                try {
                    appContext.packageManager.getApplicationInfo(packageName, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                } catch (error: Exception) {
                    // A transient PackageManager failure is not proof that the app was
                    // uninstalled. Preserve the user's existing grant and retry later.
                    IdraakDiagnostics.recordNonFatal(appContext, "plugins.registry_package_check", error)
                    true
                }
            }
            val valid = ConnectedPackagePolicy.retainInstalled(saved, installed)
            if (valid != saved) {
                persistPackages(appContext, valid)
            }
            valid
        } catch (error: Exception) {
            // Never turn a registry read/cleanup failure into an empty grant list:
            // connect() could otherwise overwrite existing user-approved packages.
            IdraakDiagnostics.recordNonFatal(appContext, "plugins.registry_read_or_cleanup", error)
            throw error
        }
    }

    fun isConnected(context: Context, packageName: String): Boolean =
        connectedPackages(context).contains(packageName)

    fun connect(context: Context, packageName: String) {
        val appContext = context.applicationContext
        try {
            val updated = connectedPackages(appContext).toMutableSet()
            updated.add(packageName)
            persistPackages(appContext, updated)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(appContext, "plugins.registry_connect", error)
            throw error
        }
    }

    fun disconnect(context: Context, packageName: String) {
        val appContext = context.applicationContext
        try {
            val updated = connectedPackages(appContext).toMutableSet()
            updated.remove(packageName)
            persistPackages(appContext, updated)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(appContext, "plugins.registry_disconnect", error)
            throw error
        }
    }

    private fun persistPackages(context: Context, updated: Set<String>) {
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val previous = preferences.getStringSet(KEY_CONNECTED_PACKAGES, emptySet())
            ?.toSet()
            ?: emptySet()
        try {
            check(
                preferences.edit()
                    .putStringSet(KEY_CONNECTED_PACKAGES, updated)
                    .commit()
            ) { "Could not durably save the app connection list." }
        } catch (error: Exception) {
            // SharedPreferences changes its in-memory map before disk I/O. Roll back
            // that map too, so a failed grant/revocation is not used in this process.
            try {
                preferences.edit()
                    .putStringSet(KEY_CONNECTED_PACKAGES, previous)
                    .commit()
            } catch (rollbackError: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    context,
                    "plugins.registry_rollback",
                    rollbackError
                )
            }
            throw error
        }
    }

    /** Finds exactly one connected app by its visible launcher label. */
    fun findConnectedPackage(context: Context, requestedName: String): String? {
        val wanted = normalize(requestedName)
        if (wanted.isBlank()) return null
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // CATEGORY_LAUNCHER does not imply CATEGORY_DEFAULT; query all matching launcher activities.
        val matches = try {
            pm.queryIntentActivities(launcher, 0)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(context.applicationContext, "plugins.connected_app_lookup", error)
            emptyList()
        }
        val connected = connectedPackages(context)
        val visible = matches.mapNotNull { info ->
            val pkg = info.activityInfo.packageName
            if (pkg !in connected || pkg == context.packageName) null
            else {
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isBlank()) null else pkg to normalize(label)
            }
        }.distinctBy { it.first }
        val exact = visible.filter { it.second == wanted }
        val candidates = if (exact.isNotEmpty()) exact else visible.filter {
            it.second.startsWith(wanted) || wanted.startsWith(it.second)
        }
        return candidates.singleOrNull()?.first
    }

    fun supportsTextShare(context: Context, packageName: String): Boolean {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(packageName)
        return try {
            context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
        } catch (_: Exception) {
            false
        }
    }

    fun supportsWebLinks(context: Context, packageName: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            .setPackage(packageName)
        return try {
            context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun normalize(value: String): String =
        value.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
}
