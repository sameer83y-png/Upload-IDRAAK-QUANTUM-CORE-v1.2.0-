package com.idraak.quantum.core

/** Shared handling for AudioRecord.read(): zero is a transient empty read, negatives are errors. */
internal object AudioReadPolicy {
    enum class Outcome { RETRY, PROCESS, FAILURE }

    fun classify(readCount: Int): Outcome = when {
        readCount < 0 -> Outcome.FAILURE
        readCount == 0 -> Outcome.RETRY
        else -> Outcome.PROCESS
    }

    /** Avoid a tight CPU spin if AudioRecord repeatedly returns an empty read. */
    fun pauseBeforeRetry(): Boolean = try {
        Thread.sleep(RETRY_DELAY_MS)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private const val RETRY_DELAY_MS = 10L
}
