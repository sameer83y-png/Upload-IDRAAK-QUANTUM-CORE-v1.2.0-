package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingSensitiveClickConfirmationTest {
    @Test
    fun confirmationSurvivesSeparateProcessorTurnsWithinExpiryWindow() {
        PendingSensitiveClickConfirmation.clear()
        PendingSensitiveClickConfirmation.set("Subscribe", 1_000L)

        assertEquals("Subscribe", PendingSensitiveClickConfirmation.peek(2_000L))
        assertEquals("Subscribe", PendingSensitiveClickConfirmation.peek(2_001L))
        PendingSensitiveClickConfirmation.clear()
    }

    @Test
    fun confirmationExpiresAfterOneMinute() {
        PendingSensitiveClickConfirmation.clear()
        PendingSensitiveClickConfirmation.set("Delete", 1_000L)

        assertNull(PendingSensitiveClickConfirmation.peek(61_001L))
        PendingSensitiveClickConfirmation.clear()
    }

    @Test
    fun confirmationCanBeCancelled() {
        PendingSensitiveClickConfirmation.set("Send", 1_000L)
        PendingSensitiveClickConfirmation.clear()

        assertNull(PendingSensitiveClickConfirmation.peek(1_001L))
    }
}
