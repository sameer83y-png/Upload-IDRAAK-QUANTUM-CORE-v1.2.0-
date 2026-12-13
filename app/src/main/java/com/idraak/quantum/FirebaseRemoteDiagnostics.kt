package com.idraak.quantum

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions

/**
 * Best-effort upload of technical diagnostics only.
 * Failed-command text, conversations, contacts, notifications and local memories are never uploaded.
 */
object FirebaseRemoteDiagnostics {
    @Volatile private var initialized = false

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext
        if (FirebaseApp.getApps(appContext).isEmpty()) return
        try {
            FirebaseAppCheck.getInstance()
                .installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance())
            initialized = true
        } catch (_: Exception) {
            // A Firebase configuration or App Check setup issue must not break offline startup.
        }
    }

    fun enqueue(context: Context, category: String, report: String) {
        val appContext = context.applicationContext
        if (FirebaseApp.getApps(appContext).isEmpty()) return
        val safeCategory = category.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
            .take(40)
        if (safeCategory !in setOf("crash", "issue", "system_exit", "suspected_anr")) return
        val safeReport = report.take(MAX_REPORT_CHARS)
        if (safeReport.isBlank()) return

        try {
            initialize(appContext)
            val auth = FirebaseAuth.getInstance()
            val submit = {
                val payload = hashMapOf(
                    "category" to safeCategory,
                    "report" to safeReport,
                    "appId" to appContext.packageName,
                    "appVersion" to appVersion(appContext),
                    "androidApi" to android.os.Build.VERSION.SDK_INT,
                    "deviceManufacturer" to android.os.Build.MANUFACTURER.take(60),
                    "deviceModel" to android.os.Build.MODEL.take(80)
                )
                FirebaseFunctions.getInstance("asia-south1")
                    .getHttpsCallable("submitDiagnosticReport")
                    .call(payload)
            }
            val user = auth.currentUser
            if (user != null) {
                submit()
            } else {
                auth.signInAnonymously().addOnSuccessListener { submit() }
            }
        } catch (_: Exception) {
            // Remote diagnostics are best-effort; local reports remain available.
        }
    }

    @Suppress("DEPRECATION")
    private fun appVersion(context: Context): String = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName ?: "unknown"} (${if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode})"
    } catch (_: Exception) {
        "unknown"
    }

    private const val MAX_REPORT_CHARS = 40_000
}
