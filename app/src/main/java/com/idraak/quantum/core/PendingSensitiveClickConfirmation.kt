package com.idraak.quantum.core

/**
 * Keeps a sensitive-action confirmation available across separate command-processor
 * instances (the foreground activity and wake-word service each create one per turn).
 * A short expiry prevents an old confirmation from authorizing a later, unrelated action.
 */
internal object PendingSensitiveClickConfirmation {
    private data class PendingClick(val target: String, val createdAtMillis: Long)

    private var pending: PendingClick? = null

    @Synchronized
    fun set(target: String, nowMillis: Long = System.currentTimeMillis()) {
        val cleanTarget = target.trim()
        pending = cleanTarget.takeIf { it.isNotEmpty() }?.let {
            PendingClick(it, nowMillis)
        }
    }

    @Synchronized
    fun peek(nowMillis: Long = System.currentTimeMillis()): String? {
        val current = pending ?: return null
        val age = nowMillis - current.createdAtMillis
        if (age !in 0..CONFIRMATION_WINDOW_MILLIS) {
            pending = null
            return null
        }
        return current.target
    }

    @Synchronized
    fun clear() {
        pending = null
    }

    private const val CONFIRMATION_WINDOW_MILLIS = 60_000L
}
