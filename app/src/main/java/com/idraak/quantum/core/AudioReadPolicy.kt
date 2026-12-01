package com.idraak.quantum.core

/** Shared handling for AudioRecord.read(): zero is transient, negatives are errors. */
internal object AudioReadPolicy {
    enum class Outcome { RETRY, PROCESS, FAILURE }

    fun classify(readCount: Int): Outcome = when {
        readCount < 0 -> Outcome.FAILURE
        readCount == 0 -> Outcome.RETRY
        else -> Outcome.PROCESS
    }

    /** Stop a broken/closed recorder instead of retrying empty reads forever. */
    fun shouldRetryEmptyRead(consecutiveEmptyReads: Int): Boolean =
        consecutiveEmptyReads in 1..MAX_CONSECUTIVE_EMPTY_READS

    /** Avoid a tight CPU spin if AudioRecord briefly returns an empty read. */
    fun pauseBeforeRetry(): Boolean = try {
        Thread.sleep(RETRY_DELAY_MS)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private const val RETRY_DELAY_MS = 10L
    private const val MAX_CONSECUTIVE_EMPTY_READS = 100
}
