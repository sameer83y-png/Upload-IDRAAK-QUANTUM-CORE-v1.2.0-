package com.idraak.quantum

import android.app.Application
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures fatal app crashes and explicitly reported non-fatal failures.
 *
 * Reports stay in app-private storage. No command text, conversation text,
 * contacts, microphone audio, or credentials are collected.
 */
class IdraakApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        IdraakDiagnostics.install(this)
        IdraakDiagnostics.recordEvent(this, "application_started")
    }
}

object IdraakDiagnostics {
    private const val DIRECTORY = "diagnostics"
    private const val CRASH_FILE = "latest_crash.txt"
    private const val EVENTS_FILE = "events.log"
    private const val MAX_EVENT_BYTES = 96 * 1024
    @Volatile private var installed = false

    @Synchronized
    fun install(application: Application) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread: Thread, error: Throwable ->
            try {
                writeFatalReport(application, thread, error)
            } catch (_: Throwable) {
                // Never prevent Android's normal crash handling if diagnostics fail.
            } finally {
                try {
                    previous?.uncaughtException(thread, error)
                } catch (_: Throwable) {
                    // The original process is already terminating.
                }
            }
        }
    }

    /** Record a short technical milestone. Do not pass user text or secrets. */
    @Synchronized
    @JvmStatic
    fun recordEvent(context: android.content.Context, event: String) {
        val safeEvent = event
            .replace(Regex("[^A-Za-z0-9_.:-]"), "_")
            .take(100)
        if (safeEvent.isBlank()) return
        try {
            val file = diagnosticsDirectory(context).resolve(EVENTS_FILE)
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(timestamp() + " | " + safeEvent)
                writer.newLine()
            }
            trimEventFile(file)
        } catch (_: Exception) {
            // Diagnostics must never interrupt normal app behavior.
        }
    }

    /** Call this from catch blocks for unexpected failures; pass a fixed component name. */
    @Synchronized
    @JvmStatic
    fun recordNonFatal(
        context: android.content.Context,
        component: String,
        error: Throwable
    ) {
        val safeComponent = component
            .replace(Regex("[^A-Za-z0-9_.:-]"), "_")
            .take(80)
        try {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val report = buildString {
                appendLine("IDRAAK NON-FATAL FAILURE REPORT")
                appendLine("Time: ${timestamp()}")
                appendLine("App: ${context.packageName}")
                appendLine("Version: ${packageInfo.versionName ?: "unknown"} (${packageInfo.versionCode})")
                appendLine("Component: ${safeComponent.ifBlank { "unknown" }}")
                appendLine("Thread: ${Thread.currentThread().name}")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine()
                appendLine(stackTraceOf(error).take(24_000))
            }
            appendBoundedReport(diagnosticsDirectory(context).resolve("latest_issue.txt"), report)
            recordEvent(context, "non_fatal_${safeComponent.ifBlank { "unknown" }}")
        } catch (_: Exception) {
            // Ignore diagnostic write failures.
        }
    }

    /** Returns the app-private latest fatal crash report, if one exists. */
    @JvmStatic
    fun latestCrashReport(context: android.content.Context): File? {
        val file = diagnosticsDirectory(context).resolve(CRASH_FILE)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    /** Returns the app-private event history, if one exists. */
    @JvmStatic
    fun eventLog(context: android.content.Context): File? {
        val file = diagnosticsDirectory(context).resolve(EVENTS_FILE)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    private fun writeFatalReport(
        context: android.content.Context,
        thread: Thread,
        error: Throwable
    ) {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val report = buildString {
            appendLine("IDRAAK FATAL CRASH REPORT")
            appendLine("Time: ${timestamp()}")
            appendLine("App: ${context.packageName}")
            appendLine("Version: ${packageInfo.versionName ?: "unknown"} (${packageInfo.versionCode})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine()
            appendLine(stackTraceOf(error).take(48_000))
        }
        appendBoundedReport(diagnosticsDirectory(context).resolve(CRASH_FILE), report)
        recordEvent(context, "fatal_crash_captured")
    }

    private fun stackTraceOf(error: Throwable): String {
        // Record exception types and code locations, but omit exception messages:
        // platform/library messages can sometimes contain user-provided text.
        return buildString {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < 8) {
                appendLine(if (depth == 0) current.javaClass.name else "Caused by: ${current.javaClass.name}")
                current.stackTrace.take(80).forEach { frame ->
                    appendLine("    at ${frame.className}.${frame.methodName}(${frame.fileName ?: "Unknown"}:${frame.lineNumber})")
                }
                current = current.cause
                depth++
            }
        }
    }

    private fun diagnosticsDirectory(context: android.content.Context): File =
        File(context.filesDir, DIRECTORY)

    private fun appendBoundedReport(file: File, report: String) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temporary, false).use { output ->
            output.write(report.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        if (file.exists() && !file.delete()) {
            temporary.delete()
            return
        }
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
    }

    private fun trimEventFile(file: File) {
        if (file.length() <= MAX_EVENT_BYTES) return
        val lines = file.readLines(Charsets.UTF_8).takeLast(500)
        file.writeText(lines.joinToString(separator = "\n", postfix = "\n"), Charsets.UTF_8)
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
}
