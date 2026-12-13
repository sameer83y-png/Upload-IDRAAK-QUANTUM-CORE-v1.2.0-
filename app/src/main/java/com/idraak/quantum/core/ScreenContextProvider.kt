package com.idraak.quantum.core

/**
 * Bounded local-only context for explicit requests to read or describe the screen.
 * Pixel OCR is Latin-only; Accessibility labels may contain Urdu/Arabic if exposed by the app.
 */
object ScreenContextProvider {
    private const val MAX_CONTEXT_CHARS = 5_000

    fun currentScreenContext(): String {
        val uiSummary = IdraakAccessibilityService.readScreenUiSummary()
        val accessibleText = IdraakAccessibilityService.readScreenText()
        val ocrText = ScreenTextStore.latestText().orEmpty()
        return buildString {
            if (uiSummary.isNotBlank()) {
                append("Visible controls and accessible labels:\n")
                append(uiSummary).append("\n\n")
            }
            if (accessibleText.isNotBlank()) {
                append("Text exposed by Android Accessibility:\n")
                append(accessibleText).append("\n\n")
            }
            if (ocrText.isNotBlank()) {
                append("Text recognized from screen pixels (Latin script OCR):\n")
                append(ocrText)
            }
        }.trim().take(MAX_CONTEXT_CHARS)
    }

    fun hasActivePixelCapture(): Boolean = ScreenFrameStore.isCapturing
}
