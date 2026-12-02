package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Test

class WakePhraseTokenPolicyTest {
    @Test
    fun acceptsEveryTokenPresentInModelVocabulary() {
        assertEquals(
            emptyList<String>(),
            WakePhraseTokenPolicy.missingTokens("▁ID RAAK", setOf("▁ID", "RAAK"))
        )
    }

    @Test
    fun reportsTokensMissingFromModelVocabulary() {
        assertEquals(
            listOf("RAAK"),
            WakePhraseTokenPolicy.missingTokens("▁ID RAAK", setOf("▁ID"))
        )
    }

    @Test
    fun ignoresRepeatedMissingTokensInDiagnostic() {
        assertEquals(
            listOf("UNKNOWN"),
            WakePhraseTokenPolicy.missingTokens("UNKNOWN UNKNOWN", emptySet())
        )
    }

    @Test
    fun normalizesOneValidBpeKeywordLine() {
        assertEquals(
            "▁ID RAAK",
            WakePhraseTokenPolicy.normalizeKeywordLine("  ▁ID   RAAK  \n")
        )
    }

    @Test
    fun rejectsEmptyOrMultiLineKeywordFiles() {
        assertEquals(null, WakePhraseTokenPolicy.normalizeKeywordLine("  \n"))
        assertEquals(null, WakePhraseTokenPolicy.normalizeKeywordLine("▁ID RAAK\nOTHER"))
    }

    @Test
    fun rejectsZeroNativeStreamHandleButAcceptsInitializedHandle() {
        org.junit.Assert.assertFalse(WakeWordNativeHandlePolicy.isUsable(0L))
        org.junit.Assert.assertTrue(WakeWordNativeHandlePolicy.isUsable(1L))
    }

    @Test
    fun rejectsKeywordLinesUsingSherpaSeparatorInsideToken() {
        assertEquals(null, WakePhraseTokenPolicy.normalizeKeywordLine("▁ID/RAAK"))
    }
}
