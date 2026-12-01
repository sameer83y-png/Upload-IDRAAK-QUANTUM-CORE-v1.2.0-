package com.idraak.quantum.core

/**
 * Centralizes the conditions for automatically starting the microphone foreground service.
 * An explicit user stop, locked screen, or previously denied permission must prevent automatic restart.
 */
internal object VoiceBackgroundPolicy {
    /** A sticky Android service restart must not override an explicit user stop. */
    fun shouldAcceptServiceStart(enabled: Boolean): Boolean = enabled

    fun shouldAutoStart(
        enabled: Boolean,
        unlocked: Boolean,
        microphoneGranted: Boolean,
        microphonePrompted: Boolean,
        notificationPermissionRequired: Boolean,
        notificationGranted: Boolean
    ): Boolean =
        enabled &&
            unlocked &&
            (microphoneGranted || !microphonePrompted) &&
            (!notificationPermissionRequired || notificationGranted)
}
