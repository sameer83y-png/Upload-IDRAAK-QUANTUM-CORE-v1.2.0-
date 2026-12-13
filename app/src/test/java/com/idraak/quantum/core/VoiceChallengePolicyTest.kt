package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceChallengePolicyTest {
    @Test
    fun generatedChallengeMatchesItsRecognizedText() {
        val challenge = VoiceChallengePolicy.create()
        assertTrue(VoiceChallengePolicy.matches(challenge, challenge))
    }

    @Test
    fun challengeDoesNotAcceptAnUnrelatedPhrase() {
        val challenge = VoiceChallengePolicy.create()
        assertFalse(VoiceChallengePolicy.matches(challenge, "یہ ایک مختلف جملہ ہے"))
    }

    @Test
    fun generatedChallengeContainsThreeWords() {
        val challenge = VoiceChallengePolicy.create()
        assertTrue(challenge.trim().split(Regex("\\s+")).size == 3)
    }
}
