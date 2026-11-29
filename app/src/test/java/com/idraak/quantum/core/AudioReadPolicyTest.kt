package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioReadPolicyTest {
    @Test
    fun negativeReadCountIsFailure() {
        assertEquals(AudioReadPolicy.Outcome.FAILURE, AudioReadPolicy.classify(-1))
        assertEquals(AudioReadPolicy.Outcome.FAILURE, AudioReadPolicy.classify(-3))
    }

    @Test
    fun zeroReadCountIsRetriedWithoutTreatingItAsFailure() {
        assertEquals(AudioReadPolicy.Outcome.RETRY, AudioReadPolicy.classify(0))
    }

    @Test
    fun positiveReadCountCanBeProcessed() {
        assertEquals(AudioReadPolicy.Outcome.PROCESS, AudioReadPolicy.classify(1))
        assertEquals(AudioReadPolicy.Outcome.PROCESS, AudioReadPolicy.classify(1600))
    }

    @Test
    fun interruptedRetryStopsAndRestoresInterruptFlag() {
        try {
            Thread.currentThread().interrupt()

            assertEquals(false, AudioReadPolicy.pauseBeforeRetry())
            assertEquals(true, Thread.currentThread().isInterrupted)
        } finally {
            // Do not leak the interrupt flag into the test runner.
            Thread.interrupted()
        }
    }
}
