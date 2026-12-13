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

    /** Returns the latest OCR text, or null until a non-empty result is available. */
    @Synchronized
    fun latestText(): String? = currentText.takeIf { it.isNotBlank() }

    @Synchronized
    internal fun clear() {
        currentText = ""
        lastUpdatedAt = 0L
    }
}
