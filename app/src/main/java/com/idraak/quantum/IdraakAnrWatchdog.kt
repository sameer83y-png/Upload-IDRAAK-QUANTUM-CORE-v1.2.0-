package com.idraak.quantum

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Best-effort UI-stall detector for Android versions without historical process-exit
 * diagnostics. A report is explicitly labelled SUSPECTED: this is not Android's
 * official ANR record and can be affected by device scheduling or debugger pauses.
 */
internal object IdraakAnrWatchdog {
    private const val STALL_THRESHOLD_MS = 15_000L
    private const val CHECK_INTERVAL_MS = 2_000L
    private const val MAX_ARCHIVES = 40
    private const val MAX_HISTORY_BYTES = 256 * 1024
    private const val MAX_HISTORY_LINES = 1_200

    private val started = AtomicBoolean(false)
    private val foregroundActivities = AtomicInteger(0)
    private val lastHeartbeat = AtomicLong(0L)
    private val heartbeatPending = AtomicBoolean(false)
    private val stallReported = AtomicBoolean(false)

    fun start(application: Application) {
        if (!started.compareAndSet(false, true)) return

        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                foregroundActivities.incrementAndGet()
            }

            override fun onActivityStopped(activity: Activity) {
                foregroundActivities.updateAndGet { count -> (count - 1).coerceAtLeast(0) }
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        val mainHandler = Handler(Looper.getMainLooper())
        val mainThread = Looper.getMainLooper().thread
        val heartbeat = Runnable {
            lastHeartbeat.set(SystemClock.elapsedRealtime())
            heartbeatPending.set(false)
            stallReported.set(false)
        }
        mainHandler.post(heartbeat)

        Thread({
            while (!Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(CHECK_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }

                if (foregroundActivities.get() <= 0) continue

                if (heartbeatPending.compareAndSet(false, true)) {
                    mainHandler.post(heartbeat)
                }

                val last = lastHeartbeat.get()
                val now = SystemClock.elapsedRealtime()
                if (last > 0L && now - last >= STALL_THRESHOLD_MS &&
                    stallReported.compareAndSet(false, true)
                ) {
                    writeSuspectedAnr(application, mainThread, now - last)
                }
            }
        }, "idraak-anr-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    private fun writeSuspectedAnr(application: Application, mainThread: Thread, stalledForMs: Long) {
        try {
            val directory = File(application.filesDir, "diagnostics")
            val archive = File(directory, "reports")
            directory.mkdirs()
            archive.mkdirs()

            val report = buildString {
                appendLine("IDRAAK SUSPECTED UI STALL REPORT")
                appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())}")
                appendLine("App: ${application.packageName}")
                appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
                appendLine("Main thread: ${mainThread.name}")
                appendLine("Heartbeat delay: ${stalledForMs}ms")
                appendLine("Threshold: ${STALL_THRESHOLD_MS}ms")
                appendLine()
                appendLine("IMPORTANT: This is a best-effort suspected UI stall, not an official Android ANR record.")
                appendLine("Scheduling delays, debugger pauses, or heavy system load can cause false positives.")
                appendLine("Main thread stack at detection time:")
                mainThread.stackTrace.take(100).forEach { frame ->
                    appendLine("    at ${frame.className}.${frame.methodName}(${frame.fileName ?: "Unknown"}:${frame.lineNumber})")
                }
            }

            writeAtomically(File(directory, "latest_suspected_anr.txt"), report)
            val history = File(directory, "suspected_anr_history.log")
            FileOutputStream(history, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("\n===== SUSPECTED UI STALL =====\n")
                writer.write(report)
                writer.newLine()
            }
            trimHistory(history)
            val archiveName = "suspected_anr_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.txt"
            writeAtomically(File(archive, archiveName), report)
            IdraakDiagnostics.appendCentralReport(application, "suspected_anr", report)
            archive.listFiles()
                ?.filter { it.isFile && it.extension == "txt" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(MAX_ARCHIVES)
                ?.forEach { it.delete() }

            IdraakDiagnostics.recordEvent(application, "suspected_ui_stall_detected")
        } catch (error: Throwable) {
            try {
                IdraakDiagnostics.recordNonFatal(
                    application,
                    "diagnostics.anr_watchdog_write",
                    error
                )
            } catch (_: Throwable) {
                // The watchdog must never crash or block normal app execution.
            }
        }
    }

    /** Keep suspected-stall history bounded without loading the whole file into memory. */
    private fun trimHistory(file: File) {
        if (file.length() <= MAX_HISTORY_BYTES) return
        val retained = java.util.ArrayDeque<String>()
        var retainedBytes = 0
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1
                retained.addLast(line)
                retainedBytes += lineBytes
                while (retained.size > MAX_HISTORY_LINES || retainedBytes > MAX_HISTORY_BYTES) {
                    val removed = retained.removeFirst()
                    retainedBytes -= removed.toByteArray(Charsets.UTF_8).size + 1
                }
            }
        }
        writeAtomically(file, retained.joinToString(separator = "\n", postfix = "\n"))
    }

    private fun writeAtomically(file: File, content: String) {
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
}
