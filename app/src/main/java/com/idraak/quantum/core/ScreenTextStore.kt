package com.idraak.quantum.core

/**
 * Holds the latest on-device OCR result for the active, user-consented screen session.
 * Text is memory-only and is cleared when MediaProjection stops.
 */
object ScreenTextStore {
    private const val MAX_TEXT_CHARS = 6_000

    @Volatile
    private var currentText: String = ""

    @Volatile
    private var rtlText: String = ""

    @Volatile
    private var iconSummary: String = ""

    @Volatile
    var lastUpdatedAt: Long = 0L
        private set

    @Synchronized
    internal fun publish(text: String) {
        // Filter common credential and financial patterns before exposing OCR to voice commands.
        currentText = text.lineSequence()
            .mapNotNull { NotificationPrivacyPolicy.sanitize(it.trim()) }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .take(MAX_TEXT_CHARS)
        lastUpdatedAt = System.currentTimeMillis()
    }

    /** Stores Urdu/Arabic OCR separately so the Latin recognizer cannot overwrite it. */
    @Synchronized
    internal fun publishRtl(text: String) {
        rtlText = text.lineSequence()
            .mapNotNull { NotificationPrivacyPolicy.sanitize(it.trim()) }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .take(MAX_TEXT_CHARS)
        lastUpdatedAt = System.currentTimeMillis()
    }

    /** Stores a short, model-qualified summary of visible unlabeled icon categories. */
    @Synchronized
    internal fun publishIconSummary(summary: String) {
        iconSummary = NotificationPrivacyPolicy.sanitize(summary.trim())
            ?.take(600).orEmpty()
        lastUpdatedAt = System.currentTimeMillis()
    }

    /** Returns the latest bounded OCR text from the Latin and RTL recognizers. */
    @Synchronized
    fun latestText(): String? {
        val combined = listOf(currentText, rtlText)
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .take(MAX_TEXT_CHARS)
        return combined.takeIf { it.isNotBlank() }
    }

    @Synchronized
    fun latestIconSummary(): String? = iconSummary.takeIf { it.isNotBlank() }

    @Synchronized
    internal fun clear() {
        currentText = ""
        rtlText = ""
        iconSummary = ""
        lastUpdatedAt = 0L
    }
}
