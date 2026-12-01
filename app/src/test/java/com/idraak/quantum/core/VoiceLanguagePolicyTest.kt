package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLanguagePolicyTest {
    @Test
    fun keepsUrduPakistanAsTheSpeechOutputLocale() {
        assertEquals(listOf("ur-PK"), VoiceLanguagePolicy.supportedLocales.map {
            "${it.language}-${it.country}"
        })
    }

    @Test
    fun enablesAutomaticInputLanguageDetectionForMultilingualWhisper() {
        assertEquals("", VoiceLanguagePolicy.recognitionLanguage)
    }
}
