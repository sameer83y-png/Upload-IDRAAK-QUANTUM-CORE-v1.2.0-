package com.idraak.quantum.core

/**
 * Keeps a sensitive-action confirmation available across separate command-processor
 * instances (the foreground activity and wake-word service each create one per turn).
 * A short expiry and the originating screen snapshot prevent stale confirmations from
 * authorizing a different control after navigation or a screen-content change.
 */
internal object PendingSensitiveClickConfirmation {
    data class Confirmation(
        val target: String,
        val screenToken: String?
    )

    private data class PendingClick(
        val target: String,
        val screenToken: String?,
        val createdAtMillis: Long
    )

    private var pending: PendingClick? = null

    /** Compatibility overload for policy tests; production confirmations must include a screen token. */
    @Synchronized
    fun set(target: String, nowMillis: Long = System.currentTimeMillis()) {
        val cleanTarget = target.trim()
        pending = cleanTarget.takeIf { it.isNotEmpty() }?.let {
            PendingClick(it, null, nowMillis)
        }
    }

    @Synchronized
    fun set(target: String, screenToken: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val cleanTarget = target.trim()
        val cleanToken = screenToken.trim()
        if (cleanTarget.isEmpty() || cleanToken.isEmpty()) {
            pending = null
            return false
        }
        pending = PendingClick(cleanTarget, cleanToken, nowMillis)
        return true
    }

    @Synchronized
    fun peekConfirmation(nowMillis: Long = System.currentTimeMillis()): Confirmation? {
        val current = pending ?: return null
        val age = nowMillis - current.createdAtMillis
        if (age !in 0..CONFIRMATION_WINDOW_MILLIS) {
            pending = null
            return null
        }
        return Confirmation(current.target, current.screenToken)
    }

    @Synchronized
    fun peek(nowMillis: Long = System.currentTimeMillis()): String? =
        peekConfirmation(nowMillis)?.target

    @Synchronized
    fun clear() {
        pending = null
    }

    private const val CONFIRMATION_WINDOW_MILLIS = 60_000L
}
