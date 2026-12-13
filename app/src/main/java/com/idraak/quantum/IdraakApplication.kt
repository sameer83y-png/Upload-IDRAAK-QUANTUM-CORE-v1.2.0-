package com.idraak.quantum

import android.app.Application
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * App-private diagnostics.
 *
 * Captures uncaught JVM crashes and explicitly reported non-fatal failures.
 * Reports contain technical stack locations and device/app metadata only;
 * exception messages and user content are deliberately excluded.
 */
class IdraakApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        IdraakDiagnostics.install(this)
        FirebaseRemoteDiagnostics.initialize(this)
        IdraakDiagnostics.recordEvent(this, "application_started")
        IdraakDiagnostics.inspectPreviousProcessExits(this)
        IdraakAnrWatchdog.start(this)
    }
}

object IdraakDiagnostics {
    private const val DIRECTORY = "diagnostics"
    private const val EVENTS_FILE = "events.log"
    private const val ISSUE_HISTORY_FILE = "issue_history.log"
    private const val CRASH_HISTORY_FILE = "crash_history.log"
    private const val MAX_EVENT_BYTES = 128 * 1024
    private const val MAX_HISTORY_BYTES = 256 * 1024
    private const val MAX_ARCHIVED_REPORTS = 40
    private const val MAX_STACK_CHARS = 48_000
    private const val MAX_EXIT_TRACE_BYTES = 64 * 1024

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
                // Diagnostics must never interfere with Android's crash handling.
            } finally {
                try {
                    previous?.uncaughtException(thread, error)
                } catch (_: Throwable) {
                    // The process is already terminating.
                }
            }
        }
    }

    /** Record a fixed technical milestone. Never pass user text or secrets. */
    @Synchronized
    @JvmStatic
    fun recordEvent(context: android.content.Context, event: String) {
        val safeEvent = sanitize(event, 100)
        if (safeEvent.isBlank()) return
        try {
            val file = diagnosticsDirectory(context).resolve(EVENTS_FILE)
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("${timestamp()} | $safeEvent")
                writer.newLine()
            }
            trimLogFile(file, MAX_EVENT_BYTES, 600)
        } catch (_: Throwable) {
            // Logging is best-effort and must not affect app behavior.
        }
    }

    /**
     * Call from catch blocks for unexpected failures.
     * Component must be a fixed technical identifier, not user-provided text.
     */
    @Synchronized
    @JvmStatic
    fun recordNonFatal(
        context: android.content.Context,
        component: String,
        error: Throwable
    ) {
        val safeComponent = sanitize(component, 80).ifBlank { "unknown" }
        when (error) {
            is SecurityException -> {
                recordEvent(context, "expected_permission_denied_$safeComponent")
                return
            }
            is java.util.concurrent.CancellationException -> {
                recordEvent(context, "expected_operation_cancelled_$safeComponent")
                return
            }
            is InterruptedException -> {
                recordEvent(context, "expected_operation_interrupted_$safeComponent")
                return
            }
        }
        try {
            val report = buildReport(
                context = context,
                title = "IDRAAK NON-FATAL FAILURE REPORT",
                component = safeComponent,
                thread = Thread.currentThread(),
                error = error
            )
            saveReport(context, "issue", report, "latest_issue.txt", ISSUE_HISTORY_FILE)
            recordEvent(context, "non_fatal_$safeComponent")
        } catch (_: Throwable) {
            // Never let diagnostics break the code that is being diagnosed.
        }
    }

    /**
     * On Android 11+, read OS-maintained previous-process exit history.
     * This can reveal ANRs and native crashes that bypass the JVM exception handler.
     * Android 10 and earlier do not expose this API.
     */
    @JvmStatic
    fun inspectPreviousProcessExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            recordEvent(context, "system_exit_history_unavailable_api_below_30")
            return
        }
        try {
            Api30ExitHistory.inspect(context)
        } catch (error: Throwable) {
            recordNonFatal(context, "diagnostics.system_exit_history", error)
            recordEvent(context, "system_exit_history_read_failed")
        }
    }

    /**
     * Isolated so Android 9/10 never need to verify method signatures or constants
     * that reference ApplicationExitInfo, which was introduced in Android 11.
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private object Api30ExitHistory {
        fun inspect(context: Context) {
            val preferences = context.getSharedPreferences("diagnostics_state", Context.MODE_PRIVATE)
            val lastSeenTimestamp = preferences.getLong("last_exit_timestamp", 0L)
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val exits = activityManager.getHistoricalProcessExitReasons(context.packageName, 0, 20)
                .sortedBy { it.timestamp }
            var newestTimestamp = lastSeenTimestamp
            for (exit in exits) {
                if (exit.timestamp <= lastSeenTimestamp) continue
                val reason = exitReasonName(exit.reason)
                if (exit.reason == ApplicationExitInfo.REASON_EXIT_SELF ||
                    exit.reason == ApplicationExitInfo.REASON_USER_REQUESTED
                ) {
                    IdraakDiagnostics.recordEvent(context, "previous_process_exit_expected_$reason")
                    if (exit.timestamp > newestTimestamp) newestTimestamp = exit.timestamp
                    continue
                }
                val report = buildString {
                    appendLine("IDRAAK PREVIOUS PROCESS EXIT REPORT")
                    appendLine("Time: ${Date(exit.timestamp)}")
                    appendLine("App: ${context.packageName}")
                    appendLine("Process: ${exit.processName ?: context.packageName}")
                    appendLine("Reason: $reason (code=${exit.reason})")
                    appendLine("Status: ${exit.status}")
                    appendLine("Importance: ${exit.importance}")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("Supported ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
                    appendLine("Memory: ${IdraakDiagnostics.deviceMemorySummary(context)}")
                    val systemTrace = if (
                        exit.reason == ApplicationExitInfo.REASON_ANR ||
                        exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        exit.reason == ApplicationExitInfo.REASON_CRASH
                    ) readExitTrace(exit) else null
                    appendLine()
                    if (systemTrace.isNullOrBlank()) {
                        appendLine("Android did not provide an additional process trace for this exit.")
                    } else {
                        appendLine("ANDROID SYSTEM TRACE (bounded to ${IdraakDiagnostics.MAX_EXIT_TRACE_BYTES} bytes):")
                        appendLine(systemTrace)
                    }
                    appendLine()
                    appendLine("This record was supplied by Android after the process had exited.")
                    appendLine("The system trace is optional and may be unavailable on some devices.")
                }
                IdraakDiagnostics.saveReport(
                    context, "system_exit", report,
                    "latest_system_exit.txt", "system_exit_history.log"
                )
                IdraakDiagnostics.recordEvent(context, "previous_process_exit_$reason")
                if (exit.timestamp > newestTimestamp) newestTimestamp = exit.timestamp
            }
            if (newestTimestamp > lastSeenTimestamp) {
                preferences.edit().putLong("last_exit_timestamp", newestTimestamp).apply()
            }
        }

        private fun readExitTrace(exit: ApplicationExitInfo): String? {
            return try {
                val stream = exit.traceInputStream ?: return null
                stream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(4 * 1024)
                    var total = 0
                    while (total < IdraakDiagnostics.MAX_EXIT_TRACE_BYTES) {
                        val count = input.read(
                            buffer, 0,
                            minOf(buffer.size, IdraakDiagnostics.MAX_EXIT_TRACE_BYTES - total)
                        )
                        if (count <= 0) break
                        output.write(buffer, 0, count)
                        total += count
                    }
                    output.toString(Charsets.UTF_8.name())
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun exitReasonName(reason: Int): String = when (reason) {
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_CRASH -> "JAVA_CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNAL"
            ApplicationExitInfo.REASON_EXIT_SELF -> "SELF_EXIT"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_OTHER -> "OTHER"
            else -> "UNKNOWN"
        }
    }

    /** Returns the latest app-private fatal crash report, if available. */
    @JvmStatic
    fun latestCrashReport(context: android.content.Context): File? =
        existingReport(context, "latest_crash.txt")

    /** Returns the latest app-private non-fatal report, if available. */
    @JvmStatic
    fun latestIssueReport(context: android.content.Context): File? =
        existingReport(context, "latest_issue.txt")

    /** Returns the app-private event history, if available. */
    @JvmStatic
    fun eventLog(context: android.content.Context): File? =
        existingReport(context, EVENTS_FILE)

    /** Returns the archive directory containing individual issue/crash reports. */
    @JvmStatic
    fun reportArchive(context: android.content.Context): File =
        diagnosticsDirectory(context).resolve("reports").apply { mkdirs() }

    private fun writeFatalReport(
        context: android.content.Context,
        thread: Thread,
        error: Throwable
    ) {
        val report = buildReport(
            context = context,
            title = "IDRAAK FATAL CRASH REPORT",
            component = "uncaught_exception",
            thread = thread,
            error = error
        )
        saveReport(context, "crash", report, "latest_crash.txt", CRASH_HISTORY_FILE)
        recordEvent(context, "fatal_crash_captured")
    }

    private fun buildReport(
        context: android.content.Context,
        title: String,
        component: String,
        thread: Thread,
        error: Throwable
    ): String {
        val packageInfo = try {
            context.packageManager.getPackageInfo(context.packageName, 0)
        } catch (_: Throwable) {
            null
        }
        val version = packageInfo?.let {
            "${it.versionName ?: "unknown"} (${it.versionCode})"
        } ?: "unknown"
        val processName = if (Build.VERSION.SDK_INT >= 28) {
            try { Application.getProcessName() } catch (_: Throwable) { context.packageName }
        } else {
            context.packageName
        }

        return buildString {
            appendLine(title)
            appendLine("Time: ${timestamp()}")
            appendLine("App: ${context.packageName}")
            appendLine("Version: $version")
            appendLine("Component: $component")
            appendLine("Process: $processName")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Supported ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Memory: ${deviceMemorySummary(context)}")
            appendLine("Exception type: ${error.javaClass.name}")
            appendLine("Note: Exception messages are omitted to protect user data.")
            appendLine()
            appendLine(stackTraceOf(error).take(MAX_STACK_CHARS))
        }
    }

    /** Adds non-sensitive hardware capacity details to reports for offline-model compatibility checks. */
    private fun deviceMemorySummary(context: Context): String {
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return "unavailable"
            val memory = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(memory)
            val totalRam = if (memory.totalMem > 0L) {
                String.format(
                    Locale.US,
                    "%.2f GB",
                    memory.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
                )
            } else {
                "unknown"
            }
            "total=$totalRam; appMemoryClass=${manager.memoryClass} MB; " +
                "largeMemoryClass=${manager.largeMemoryClass} MB"
        } catch (_: Throwable) {
            "unavailable"
        }
    }
    private fun stackTraceOf(error: Throwable): String = buildString {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 12) {
            appendLine(if (depth == 0) current.javaClass.name else "Caused by: ${current.javaClass.name}")
            current.stackTrace.take(100).forEach { frame ->
                appendLine("    at ${frame.className}.${frame.methodName}(${frame.fileName ?: "Unknown"}:${frame.lineNumber})")
            }
            current = current.cause
            depth++
        }
    }

    /**
     * Append a complete technical report to the single chronological report feed.
     * Report bodies must not contain user commands, conversation text, or credentials.
     */
    @Synchronized
    @JvmStatic
    fun appendCentralReport(context: Context, category: String, report: String) {
        val safeCategory = sanitize(category, 40).ifBlank { "technical" }
        try {
            val directory = diagnosticsDirectory(context)
            directory.mkdirs()
            val file = directory.resolve("all_reports.log")
            FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("\n===== $safeCategory | ${timestamp()} =====\n")
                writer.write(report.take(MAX_STACK_CHARS + 4_000))
                writer.newLine()
            }
            trimCentralReportFile(file)
        } catch (_: Throwable) {
            // Central reporting must never interrupt the app or the original failure.
        }
    }

    @Synchronized
    private fun saveReport(
        context: android.content.Context,
        type: String,
        report: String,
        latestName: String,
        historyName: String
    ) {
        appendCentralReport(context, type, report)
        val directory = diagnosticsDirectory(context)
        directory.mkdirs()
        val archive = reportArchive(context)
        val archiveName = "${type}_${fileTimestamp()}_${UUID.randomUUID().toString().take(8)}.txt"
        writeAtomically(archive.resolve(archiveName), report)
        writeAtomically(directory.resolve(latestName), report)
        appendHistory(directory.resolve(historyName), report)
        trimArchive(archive)
        FirebaseRemoteDiagnostics.enqueue(context, type, report)
    }

    private fun writeAtomically(file: File, content: String) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temporary, false).use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
    }

    private fun appendHistory(file: File, report: String) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("\n===== REPORT =====\n")
            writer.write(report)
            writer.newLine()
        }
        trimLogFile(file, MAX_HISTORY_BYTES, 1200)
    }

    /**
     * Keep the central feed bounded while retaining complete report entries.
     * A plain line-based tail can cut the first retained report in half.
     */
    private fun trimCentralReportFile(file: File) {
        val maxBytes = MAX_HISTORY_BYTES * 2
        val maxBlockBytes = MAX_STACK_CHARS + 4_096
        if (file.length() <= maxBytes) return

        val retained = java.util.ArrayDeque<String>()
        var retainedBytes = 0
        var current = StringBuilder()
        var currentBytes = 0
        var currentTruncated = false

        fun keepCurrent() {
            if (current.isEmpty()) return
            val block = current.toString()
            val size = block.toByteArray(Charsets.UTF_8).size
            retained.addLast(block)
            retainedBytes += size
            while (retained.isNotEmpty() &&
                (retainedBytes > maxBytes || retained.size > 80)
            ) {
                retainedBytes -= retained.removeFirst().toByteArray(Charsets.UTF_8).size
            }
            current = StringBuilder()
            currentBytes = 0
            currentTruncated = false
        }

        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                if (line.startsWith("===== ") && current.isNotEmpty()) {
                    keepCurrent()
                }
                if (!currentTruncated) {
                    val lineWithNewline = "$line\n"
                    val lineBytes = lineWithNewline.toByteArray(Charsets.UTF_8).size
                    if (currentBytes + lineBytes <= maxBlockBytes) {
                        current.append(lineWithNewline)
                        currentBytes += lineBytes
                    } else {
                        current.append("[Report content truncated while retaining central history.]\n")
                        currentTruncated = true
                    }
                }
            }
        }
        keepCurrent()
        writeAtomically(file, retained.joinToString(separator = ""))
    }

    private fun trimLogFile(file: File, maxBytes: Int, maxLines: Int) {
        if (file.length() <= maxBytes) return
        val lines = file.readLines(Charsets.UTF_8).takeLast(maxLines)
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText(lines.joinToString(separator = "\n", postfix = "\n"), Charsets.UTF_8)
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
    }

    private fun trimArchive(directory: File) {
        val reports = directory.listFiles()
            ?.filter { it.isFile && it.extension == "txt" }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        reports.drop(MAX_ARCHIVED_REPORTS).forEach { it.delete() }
    }

    private fun existingReport(context: android.content.Context, name: String): File? {
        val file = diagnosticsDirectory(context).resolve(name)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    private fun diagnosticsDirectory(context: android.content.Context): File =
        File(context.filesDir, DIRECTORY)

    private fun sanitize(value: String, maxLength: Int): String =
        value.replace(Regex("[^A-Za-z0-9_.:-]"), "_").take(maxLength)

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())

    private fun fileTimestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
}
