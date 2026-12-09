package com.idraak.quantum

import android.widget.EditText
import android.text.InputType
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

class DiagnosticsActivity : FragmentActivity() {
    private lateinit var reportView: TextView
    private val accent = Color.rgb(67, 218, 255)

    private var diagnosticsAuthorized = false
    private var reauthenticationRequired = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        diagnosticsAuthorized = !com.idraak.quantum.core.AppLockManager(this).isEnabled()
        if (diagnosticsAuthorized) renderDiagnostics() else showDiagnosticsUnlockScreen()
    }

    override fun onResume() {
        super.onResume()
        if (reauthenticationRequired &&
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            reauthenticationRequired = false
            diagnosticsAuthorized = false
            showDiagnosticsUnlockScreen()
        }
    }

    override fun onStop() {
        if (diagnosticsAuthorized &&
            !isFinishing &&
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            reauthenticationRequired = true
            diagnosticsAuthorized = false
        }
        super.onStop()
    }

    private fun showDiagnosticsUnlockScreen() {
        diagnosticsAuthorized = false
        val lockManager = com.idraak.quantum.core.AppLockManager(this)
        if (!lockManager.isEnabled()) {
            diagnosticsAuthorized = true
            renderDiagnostics()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            setBackgroundColor(Color.rgb(5, 10, 23))
        }
        root.addView(TextView(this).apply {
            text = "PRIVATE DIAGNOSTICS"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(accent)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "نجی رپورٹس دیکھنے کے لیے شناخت کی تصدیق کریں"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(0), dp(14), dp(0), dp(18))
        }, matchWrap())
        val password = EditText(this).apply {
            hint = "App password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(18, 28, 45))
        }
        root.addView(password, matchWrap())
        val status = TextView(this).apply {
            setTextColor(Color.rgb(255, 130, 130))
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(10), dp(0), dp(4))
        }
        root.addView(status, matchWrap())
        root.addView(Button(this).apply {
            text = "UNLOCK DIAGNOSTICS"
            setOnClickListener {
                val entered = password.text.toString().toCharArray()
                val valid = try { lockManager.verify(entered) }
                finally { entered.fill('\u0000') }
                if (valid) {
                    diagnosticsAuthorized = true
                    renderDiagnostics()
                } else {
                    password.text.clear()
                    status.text = "پاس ورڈ درست نہیں۔ دوبارہ کوشش کریں۔"
                }
            }
        }, matchWrap().apply { topMargin = dp(12) })
        if (getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getBoolean("face_unlock_enabled", false)
        ) {
            root.addView(Button(this).apply {
                text = "UNLOCK WITH DEVICE BIOMETRIC"
                setOnClickListener {
                    val available = BiometricManager.from(this@DiagnosticsActivity)
                        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    if (available != BiometricManager.BIOMETRIC_SUCCESS) {
                        status.text = "Biometric دستیاب نہیں۔ App password استعمال کریں۔"
                    } else {
                        val prompt = BiometricPrompt(
                            this@DiagnosticsActivity,
                            mainExecutor,
                            object : BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(
                                    result: BiometricPrompt.AuthenticationResult
                                ) {
                                    diagnosticsAuthorized = true
                                    renderDiagnostics()
                                }
                                override fun onAuthenticationError(
                                    errorCode: Int,
                                    errString: CharSequence
                                ) {
                                    status.text = errString.toString()
                                }
                                override fun onAuthenticationFailed() {
                                    status.text = "Biometric match نہیں ہوا۔ دوبارہ کوشش کریں۔"
                                }
                            }
                        )
                        prompt.authenticate(
                            BiometricPrompt.PromptInfo.Builder()
                                .setTitle("Unlock Idraak Diagnostics")
                                .setSubtitle("Use the biometric enrolled on this phone")
                                .setNegativeButtonText("USE PASSWORD")
                                .build()
                        )
                    }
                }
            }, matchWrap().apply { topMargin = dp(8) })
        }
        root.addView(Button(this).apply {
            text = "BACK"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = dp(14) })
        setContentView(root)
    }

    private fun renderDiagnostics() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            setBackgroundColor(Color.rgb(5, 10, 23))
        }

        root.addView(TextView(this).apply {
            text = "IDRAAK DIAGNOSTICS"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(accent)
            setPadding(dp(0), dp(0), dp(0), dp(12))
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "Reports are stored privately on this device. Crash reports omit exception messages. Failed-command reports include the command and failure text for debugging. Sharing happens only when you choose it."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(dp(0), dp(0), dp(0), dp(14))
        }, matchWrap())

        addAction(root, "VIEW ALL REPORTS (CHRONOLOGICAL)") {
            showReport("all_reports.log", "No diagnostic reports have been recorded yet.")
        }
        addAction(root, "VIEW LATEST CRASH REPORT") {
            showReport("latest_crash.txt", "No fatal crash report has been recorded.")
        }
        addAction(root, "VIEW ALL CRASH HISTORY") {
            showReport("crash_history.log", "No fatal crash history has been recorded.")
        }
        addAction(root, "VIEW LATEST ERROR REPORT") {
            showReport("latest_issue.txt", "No non-fatal error report has been recorded.")
        }
        addAction(root, "VIEW ALL ERROR HISTORY") {
            showReport("issue_history.log", "No non-fatal error history has been recorded.")
        }
        addAction(root, "VIEW ARCHIVED REPORTS") {
            showArchivedReports()
        }
        addAction(root, "VIEW LATEST SUSPECTED UI STALL") {
            showReport("latest_suspected_anr.txt", "No suspected UI stall has been recorded.")
        }
        addAction(root, "VIEW SUSPECTED UI STALL HISTORY") {
            showReport("suspected_anr_history.log", "No suspected UI stall history has been recorded.")
        }
        addAction(root, "VIEW LATEST ANDROID EXIT REPORT") {
            showReport("latest_system_exit.txt", "No Android process-exit report has been recorded.")
        }
        addAction(root, "VIEW ANDROID EXIT HISTORY") {
            showReport("system_exit_history.log", "No Android process-exit history has been recorded.")
        }
        addAction(root, "VIEW EVENT HISTORY") {
            showReport("events.log", "No diagnostic events have been recorded.")
        }
        addAction(root, "VIEW FAILED COMMAND HISTORY") {
            showFailedCommands()
        }
        addAction(root, "RUN DIAGNOSTICS SELF-TEST") {
            runDiagnosticsSelfTest()
        }

        addAction(root, "SHARE DIAGNOSTIC SUMMARY") {
            shareDiagnostics()
        }

        addAction(root, "CLEAR DIAGNOSTIC REPORTS") {
            AlertDialog.Builder(this)
                .setTitle("Clear diagnostic reports?")
                .setMessage("This permanently deletes saved crash/error reports, failed-command reports, archives and event history. It does not delete your saved memories or conversation history.")
                .setNegativeButton("CANCEL", null)
                .setPositiveButton("CLEAR REPORTS") { _, _ -> clearDiagnostics() }
                .show()
        }

        reportView = TextView(this).apply {
            text = "Select a report above to view it here."
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(16), dp(12), dp(16))
            setBackgroundColor(Color.rgb(18, 28, 45))
            setTextIsSelectable(true)
        }
        reportView.minHeight = (resources.displayMetrics.density * 180).toInt()
        root.addView(reportView, matchWrap())

        // Keep the entire diagnostics page scrollable, including all report buttons.
        // The previous report-only scroll area was pushed off-screen by the long button list.
        val pageScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(pageScroll)
    }

    private fun addAction(root: LinearLayout, label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        }, matchWrap().apply { topMargin = dp(5); bottomMargin = dp(5) })
    }

    private fun showReport(name: String, emptyMessage: String) {
        val file = File(File(filesDir, "diagnostics"), name)
        reportView.text = readFile(file, emptyMessage)
    }

    private fun showFailedCommands() {
        val failures = com.idraak.quantum.core.CommandErrorStore(applicationContext).recent(100)
        reportView.text = if (failures.isEmpty()) {
            "No failed commands have been recorded."
        } else {
            failures.joinToString("\n\n") { entry ->
                val time = java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss.SSS Z",
                    java.util.Locale.US
                ).format(java.util.Date(entry.createdAt))
                "===== FAILED COMMAND | $time =====\nCommand: ${entry.command}\nFailure: ${entry.error}"
            }
        }
    }
    private fun showArchivedReports() {
        val archive = File(File(filesDir, "diagnostics"), "reports")
        val reports = archive.listFiles()
            ?.filter { it.isFile && it.extension == "txt" }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

        if (reports.isEmpty()) {
            reportView.text = "No archived reports have been recorded."
            return
        }

        val combined = reports.joinToString("\n\n") { file ->
            "===== ${file.name} =====\n" + readFile(file, "[Could not read report]")
        }
        val displayLimit = 60_000
        reportView.text = if (combined.length > displayLimit) {
            combined.take(displayLimit) +
                "\n\n[OLDER ARCHIVE CONTENT OMITTED: showing the newest reports first.]"
        } else {
            combined
        }
    }

    private fun readFile(file: File, emptyMessage: String): String {
        return if (file.isFile && file.length() > 0L) {
            try {
                val content = file.readText(Charsets.UTF_8)
                val displayLimit = 250_000
                if (content.length > displayLimit) {
                    "[SHOWING NEWEST CONTENT; OLDER CONTENT EXCEEDS THE 250,000 CHARACTER DISPLAY LIMIT.]\n\n" + content.takeLast(displayLimit)
                } else content
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "diagnostics.report_read", error)
                "Could not read this report."
            }
        } else emptyMessage
    }


    private fun runDiagnosticsSelfTest() {
        val marker = "IDRAAK_DIAGNOSTICS_SELF_TEST_${System.currentTimeMillis()}"
        val componentMarker = "diagnostics_self_test_${System.currentTimeMillis()}"
        val eventMarker = "diagnostics_self_test_passed_$marker"
        var archiveProbe: File? = null
        try {
            // Exercise the same non-fatal reporting path used by real app components.
            // The synthetic exception contains no user data and its message is omitted
            // by IdraakDiagnostics before the report is saved.
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                componentMarker,
                IllegalStateException("Synthetic diagnostics pipeline self-test.")
            )
            IdraakDiagnostics.appendCentralReport(
                applicationContext,
                "self_test",
                "DIAGNOSTICS SELF-TEST\nMarker: $marker\nPurpose: verify report storage and error-report pipeline."
            )
            IdraakDiagnostics.recordEvent(applicationContext, eventMarker)

            val directory = File(filesDir, "diagnostics")
            val centralReport = File(directory, "all_reports.log")
            val eventLog = File(directory, "events.log")
            val latestIssue = File(directory, "latest_issue.txt")
            val issueHistory = File(directory, "issue_history.log")
            val reportReadable = centralReport.isFile &&
                centralReport.readText(Charsets.UTF_8).contains(marker)
            val eventReadable = eventLog.isFile &&
                eventLog.readText(Charsets.UTF_8).contains(eventMarker)
            val latestIssueReadable = latestIssue.isFile &&
                latestIssue.readText(Charsets.UTF_8).contains(componentMarker)
            val issueHistoryReadable = issueHistory.isFile &&
                issueHistory.readText(Charsets.UTF_8).contains(componentMarker)

            val archiveDirectory = IdraakDiagnostics.reportArchive(applicationContext)
            val archivedIssueReadable = archiveDirectory.listFiles()
                ?.filter { it.isFile && it.extension == "txt" }
                ?.any { file ->
                    try {
                        file.readText(Charsets.UTF_8).contains(componentMarker)
                    } catch (_: Exception) {
                        false
                    }
                } == true

            archiveProbe = File(archiveDirectory, "self_test_${System.currentTimeMillis()}.tmp")
            archiveProbe.writeText(marker, Charsets.UTF_8)
            val archiveReadable = archiveProbe.isFile &&
                archiveProbe.readText(Charsets.UTF_8) == marker
            val archiveDeleted = archiveProbe.delete()

            val checks = listOf(
                "central report feed" to reportReadable,
                "event history" to eventReadable,
                "latest non-fatal report" to latestIssueReadable,
                "non-fatal history" to issueHistoryReadable,
                "individual archived error report" to archivedIssueReadable,
                "archive create/read/delete" to (archiveReadable && archiveDeleted)
            )
            val failedChecks = checks.filterNot { it.second }.map { it.first }
            if (failedChecks.isNotEmpty()) {
                throw java.io.IOException(
                    "Diagnostics self-test failed: ${failedChecks.joinToString()}"
                )
            }

            reportView.text = buildString {
                appendLine("DIAGNOSTICS SELF-TEST: PASS")
                appendLine()
                checks.forEach { (name, passed) ->
                    appendLine("${if (passed) "PASS" else "FAIL"}  $name")
                }
                appendLine()
                appendLine("A synthetic non-fatal error was sent through the production reporting path.")
                appendLine("No real crash was triggered. This test does not prove every app failure is automatically detectable.")
            }
        } catch (error: Exception) {
            archiveProbe?.let { probe -> if (probe.exists()) probe.delete() }
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                "diagnostics.self_test",
                error
            )
            reportView.text = "DIAGNOSTICS SELF-TEST: FAILED\n\nThe report pipeline could not complete every storage check. A technical failure record was submitted when possible. Please share the diagnostic summary."
        }
    }

    private fun clearDiagnostics() {
        val directory = File(filesDir, "diagnostics")
        val names = listOf(
            "all_reports.log",
            "latest_crash.txt",
            "latest_issue.txt",
            "crash_history.log",
            "issue_history.log",
            "latest_system_exit.txt",
            "system_exit_history.log",
            "latest_suspected_anr.txt",
            "suspected_anr_history.log",
            "events.log"
        )
        var deleted = 0
        var failed = 0
        var found = 0
        names.forEach { name ->
            val file = File(directory, name)
            if (file.exists()) {
                found++
                if (file.delete()) deleted++
                else {
                    failed++
                    IdraakDiagnostics.recordEvent(this, "diagnostics_report_delete_failed")
                }
            }
        }
        val commandErrorStore = com.idraak.quantum.core.CommandErrorStore(applicationContext)
        val commandErrorCount = commandErrorStore.recent(100).size
        found += commandErrorCount
        try {
            commandErrorStore.clear()
            deleted += commandErrorCount
        } catch (error: Exception) {
            failed++
            IdraakDiagnostics.recordNonFatal(applicationContext, "diagnostics.clear_command_errors", error)
        }
        val archive = File(directory, "reports")
        archive.listFiles()?.forEach {
            if (it.isFile) {
                found++
                if (it.delete()) deleted++
                else {
                    failed++
                    IdraakDiagnostics.recordEvent(this, "diagnostics_archive_delete_failed")
                }
            }
        }
        reportView.text = when {
            failed > 0 ->
                "Partially cleared: $deleted item(s) cleared; $failed item(s) could not be cleared. Check the new diagnostic event history."
            deleted > 0 ->
                "Diagnostic reports cleared. New events may be recorded as the app continues running."
            found == 0 ->
                "There were no saved diagnostic reports to clear."
            else ->
                "Diagnostic reports were found, but none could be deleted. Check storage access and try again."
        }
    }

    private fun shareDiagnostics() {
        val directory = File(filesDir, "diagnostics")
        val names = listOf(
            "all_reports.log",
            "latest_crash.txt",
            "crash_history.log",
            "latest_issue.txt",
            "issue_history.log",
            "latest_system_exit.txt",
            "system_exit_history.log",
            "latest_suspected_anr.txt",
            "suspected_anr_history.log",
            "events.log"
        )
        val sections = mutableListOf<String>()
        names.forEach { name ->
            val file = File(directory, name)
            if (file.isFile && file.length() > 0L) {
                sections.add("===== $name =====\n" + readFile(file, "[No data]"))
            }
        }

        val archive = File(directory, "reports")
        archive.listFiles()
            ?.filter { it.isFile && it.extension == "txt" }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { file ->
                sections.add("===== archive/${file.name} =====\n" + readFile(file, "[Could not read report]"))
            }

        val commandFailures = com.idraak.quantum.core.CommandErrorStore(applicationContext).recent(100)
        if (commandFailures.isNotEmpty()) {
            sections.add(
                "===== failed_commands (latest ${commandFailures.size}) =====\n" +
                    commandFailures.joinToString("\n\n") { entry ->
                        "Time: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", java.util.Locale.US).format(java.util.Date(entry.createdAt))}\n" +
                            "Command: ${entry.command}\nFailure: ${entry.error}"
                    }
            )
        }
        val fullSummary = if (sections.isEmpty()) {
            "Idraak diagnostics: no reports or events recorded yet."
        } else {
            "IDRAAK DIAGNOSTIC SUMMARY\n\n" + sections.joinToString("\n\n")
        }
        val shareLimit = 100_000
        val summary = if (fullSummary.length > shareLimit) {
            fullSummary.take(shareLimit) +
                "\n\n[REPORT TRUNCATED: the share limit was reached. Open Diagnostics and view individual history files for the remaining content.]"
        } else {
            fullSummary
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Idraak diagnostic report")
            putExtra(Intent.EXTRA_TEXT, summary)
        }
        try {
            startActivity(Intent.createChooser(send, "Share diagnostics"))
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                "diagnostics.share",
                error
            )
            reportView.text = "Could not open Android's share sheet. Please try again or copy the report from this screen."
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
}
