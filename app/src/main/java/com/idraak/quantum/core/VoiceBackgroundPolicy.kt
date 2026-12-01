package com.idraak.quantum.core

/**
 * Centralizes the conditions for automatically starting the microphone foreground service.
 * An explicit user stop or a missing Android permission must always win over auto-start.
 */
internal object VoiceBackgroundPolicy {
    fun shouldAutoStart(
        enabled: Boolean,
        unlocked: Boolean,
        microphoneGranted: Boolean,
        notificationPermissionRequired: Boolean,
        notificationGranted: Boolean
    ): Boolean =
        enabled &&
            unlocked &&
            microphoneGranted &&
            (!notificationPermissionRequired || notificationGranted)
}
