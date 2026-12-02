package com.idraak.quantum.core

import java.util.Locale

/**
 * Whisper input is multilingual and auto-detects the spoken language.
 * Idraak's speech output remains Urdu (Pakistan) as selected by the user.
 */
internal object VoiceLanguagePolicy {
    /** Empty language hint enables Whisper's multilingual language auto-detection. */
    const val recognitionLanguage = ""

    val supportedLocales: List<Locale>
        get() = listOf(Locale("ur", "PK"))
}
