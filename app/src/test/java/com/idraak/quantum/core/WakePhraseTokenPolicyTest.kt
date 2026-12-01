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
}
