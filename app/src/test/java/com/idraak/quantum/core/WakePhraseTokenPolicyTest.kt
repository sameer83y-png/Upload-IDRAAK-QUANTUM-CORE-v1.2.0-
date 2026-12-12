package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Test

class WakePhraseTokenPolicyTest {
    @Test
    fun acceptsEveryTokenPresentInModelVocabularyAcrossVariants() {
        assertEquals(
            emptyList<String>(),
            WakePhraseTokenPolicy.missingTokens(
                "▁ID RAAK\n▁IDR AK",
                setOf("▁ID", "RAAK", "▁IDR", "AK")
            )
        )
    }

    @Test
    fun reportsTokensMissingFromAnyVariant() {
        assertEquals(
            listOf("RAAK", "AK"),
            WakePhraseTokenPolicy.missingTokens(
                "▁ID RAAK\n▁IDR AK",
                setOf("▁ID", "▁IDR")
            )
        )
    }

    @Test
    fun ignoresRepeatedMissingTokensInDiagnostic() {
        assertEquals(
            listOf("UNKNOWN"),
            WakePhraseTokenPolicy.missingTokens("UNKNOWN UNKNOWN\nUNKNOWN", emptySet())
        )
    }

    @Test
    fun normalizesMultipleValidBpeKeywordLines() {
        assertEquals(
            "▁ID RAAK\n▁AD RAAK",
            WakePhraseTokenPolicy.normalizeKeywordLine("  ▁ID   RAAK  \n ▁AD  RAAK \n")
        )
    }

    @Test
    fun rejectsEmptyOrMalformedKeywordFiles() {
        assertEquals(null, WakePhraseTokenPolicy.normalizeKeywordLine("  \n"))
        assertEquals(null, WakePhraseTokenPolicy.normalizeKeywordLine("▁ID/RAAK\nOTHER"))
    }

    @Test
    fun removesDuplicateKeywordLines() {
        assertEquals(
            "▁ID RAAK",
            WakePhraseTokenPolicy.normalizeKeywordLine("▁ID RAAK\n ▁ID   RAAK ")
        )
    }

    @Test
    fun rejectsZeroNativeStreamHandleButAcceptsInitializedHandle() {
        org.junit.Assert.assertFalse(WakeWordNativeHandlePolicy.isUsable(0L))
        org.junit.Assert.assertTrue(WakeWordNativeHandlePolicy.isUsable(1L))
    }
}
