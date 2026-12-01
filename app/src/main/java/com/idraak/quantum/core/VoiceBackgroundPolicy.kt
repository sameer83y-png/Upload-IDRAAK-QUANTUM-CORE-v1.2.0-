package com.idraak.quantum.core

/**
 * Centralizes the conditions for automatically starting the microphone foreground service.
 * An explicit user stop or a missing Android permission must always win over auto-start.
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
