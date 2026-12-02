package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun emptyReadsHaveABoundedRetryWindow() {
        assertTrue(AudioReadPolicy.shouldRetryEmptyRead(1))
        assertTrue(AudioReadPolicy.shouldRetryEmptyRead(100))
        assertFalse(AudioReadPolicy.shouldRetryEmptyRead(101))
        assertFalse(AudioReadPolicy.shouldRetryEmptyRead(0))
    }

    @Test
    fun interruptedRetryStopsAndRestoresInterruptFlag() {
        try {
            Thread.currentThread().interrupt()
            assertFalse(AudioReadPolicy.pauseBeforeRetry())
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
