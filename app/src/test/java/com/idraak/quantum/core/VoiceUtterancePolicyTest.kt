package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceUtterancePolicyTest {
    @Test
    fun progressAnnouncementDoesNotResumeMicrophoneCapture() {
        assertFalse(VoiceUtterancePolicy.shouldResumeListening("idraak-execution-progress"))
    }

    @Test
    fun finalReplyAndUnknownUtterancesCanResumeListening() {
        assertTrue(VoiceUtterancePolicy.shouldResumeListening("idraak-background-reply"))
        assertTrue(VoiceUtterancePolicy.shouldResumeListening(null))
    }
}
