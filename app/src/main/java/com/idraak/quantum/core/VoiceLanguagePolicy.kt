package com.idraak.quantum.core

import java.util.Locale

/** Idraak voice recognition and speech output are Urdu-only. */
internal object VoiceLanguagePolicy {
    const val recognitionLanguage = "ur"

    val supportedLocales: List<Locale>
        get() = listOf(Locale("ur", "PK"))
}
