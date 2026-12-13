package com.idraak.quantum.core

/**
 * Bounded local-only context for explicit requests to read or describe the screen.
 * Pixel OCR combines Latin ML Kit with local Tesseract Urdu/Arabic models; MobileCLIP-S0 compares unlabeled image controls against local icon categories.
 */
object ScreenContextProvider {
    private const val MAX_CONTEXT_CHARS = 5_000

    fun currentScreenContext(): String {
        val uiSummary = IdraakAccessibilityService.readScreenUiSummary()
        val accessibleText = IdraakAccessibilityService.readScreenText()
        val ocrText = ScreenTextStore.latestText().orEmpty()
        val iconSummary = ScreenTextStore.latestIconSummary().orEmpty()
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
                append("Text recognized from screen pixels (Latin, Urdu and Arabic OCR):\n")
                append(ocrText).append("\n\n")
            }
            if (iconSummary.isNotBlank()) {
                append("Possible icon categories from the local MobileCLIP-S0 model (not app-brand confirmation):\n")
                append(iconSummary)
            }
        }.trim().take(MAX_CONTEXT_CHARS)
    }

    fun hasActivePixelCapture(): Boolean = ScreenFrameStore.isCapturing
}
