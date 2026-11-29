package com.idraak.quantum

import android.app.Activity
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

class DiagnosticsActivity : Activity() {
    private lateinit var reportView: TextView
    private val accent = Color.rgb(67, 218, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 24, 20, 24)
            setBackgroundColor(Color.rgb(5, 10, 23))
        }

        root.addView(TextView(this).apply {
            text = "IDRAAK DIAGNOSTICS"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(accent)
            setPadding(0, 0, 0, 12)
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "Reports stay inside this app unless you choose to share them. Technical reports may contain device and stack-trace details."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 0, 0, 14)
        }, matchWrap())

        addAction(root, "VIEW LATEST CRASH REPORT") {
            showReport("diagnostics/latest_crash.txt", "No fatal crash report has been recorded.")
        }
        addAction(root, "VIEW LATEST ERROR REPORT") {
            showReport("diagnostics/latest_issue.txt", "No non-fatal error report has been recorded.")
        }
        addAction(root, "VIEW EVENT HISTORY") {
            showReport("diagnostics/events.log", "No diagnostic events have been recorded.")
        }
        addAction(root, "SHARE DIAGNOSTIC SUMMARY") {
            shareDiagnostics()
        }

        addAction(root, "CLEAR DIAGNOSTIC REPORTS") {
            AlertDialog.Builder(this)
                .setTitle("Clear diagnostic reports?")
                .setMessage("This permanently deletes the saved crash report, latest error report, and event history from this app. It does not affect your memories or command history.")
                .setNegativeButton("CANCEL", null)
                .setPositiveButton("CLEAR REPORTS") { _, _ ->
                    clearDiagnostics()
                }
                .show()
        }

        reportView = TextView(this).apply {
            text = "Select a report above to view it here."
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(12, 16, 12, 16)
            setBackgroundColor(Color.rgb(18, 28, 45))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this)
        scroll.addView(reportView)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
    }

    private fun addAction(root: LinearLayout, label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        }, matchWrap().apply { topMargin = 6; bottomMargin = 6 })
    }

    private fun showReport(relativePath: String, emptyMessage: String) {
        val file = File(filesDir, relativePath)
        reportView.text = if (file.isFile && file.length() > 0L) {
            try {
                file.readText(Charsets.UTF_8).takeLast(60_000)
            } catch (error: Exception) {
                "Could not read this report: ${error.message ?: "unknown error"}"
            }
        } else {
            emptyMessage
        }
    }

    private fun clearDiagnostics() {
        val directory = File(filesDir, "diagnostics")
        val names = listOf("latest_crash.txt", "latest_issue.txt", "events.log")
        var deleted = 0
        names.forEach { name ->
            val file = File(directory, name)
            if (file.exists() && file.delete()) deleted++
        }
        reportView.text = if (deleted > 0) {
            "Diagnostic reports cleared. New events may be recorded as the app continues running."
        } else {
            "There were no saved diagnostic reports to clear."
        }
    }

    private fun shareDiagnostics() {
        val names = listOf(
            "latest_crash.txt",
            "latest_issue.txt",
            "events.log"
        )
        val directory = File(filesDir, "diagnostics")
        val sections = names.mapNotNull { name ->
            val file = File(directory, name)
            if (file.isFile && file.length() > 0L) {
                try {
                    "===== $name =====\n" + file.readText(Charsets.UTF_8).takeLast(20_000)
                } catch (_: Exception) {
                    "===== $name =====\n[Could not read file]"
                }
            } else null
        }
        val summary = if (sections.isEmpty()) {
            "Idraak diagnostics: no reports or events recorded yet."
        } else {
            "IDRAAK DIAGNOSTIC SUMMARY\n\n" + sections.joinToString("\n\n")
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Idraak diagnostic report")
            putExtra(Intent.EXTRA_TEXT, summary)
        }
        startActivity(Intent.createChooser(send, "Share diagnostics"))
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
}
