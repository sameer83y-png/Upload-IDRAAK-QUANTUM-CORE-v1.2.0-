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
    fun confirmationIsBoundToTheScreenSnapshot() {
        PendingSensitiveClickConfirmation.clear()
        assertEquals(
            true,
            PendingSensitiveClickConfirmation.set("Delete", "screen-token-a", 1_000L)
        )

        val pending = PendingSensitiveClickConfirmation.peekConfirmation(2_000L)
        assertEquals("Delete", pending?.target)
        assertEquals("screen-token-a", pending?.screenToken)
        PendingSensitiveClickConfirmation.clear()
    }

    @Test
    fun productionConfirmationRejectsBlankScreenToken() {
        PendingSensitiveClickConfirmation.clear()

        assertEquals(false, PendingSensitiveClickConfirmation.set("Send", "  ", 1_000L))
        assertNull(PendingSensitiveClickConfirmation.peekConfirmation(1_001L))
    }

    @Test
    fun confirmationCanBeCancelled() {
        PendingSensitiveClickConfirmation.set("Send", 1_000L)
        PendingSensitiveClickConfirmation.clear()

        assertNull(PendingSensitiveClickConfirmation.peek(1_001L))
    }
}
