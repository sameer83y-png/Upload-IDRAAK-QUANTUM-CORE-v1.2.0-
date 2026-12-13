package com.idraak.quantum.core

/**
 * Centralizes the conditions for automatically starting the microphone foreground service.
 * An explicit user stop, locked screen, or previously denied permission must prevent automatic restart.
 */
internal object VoiceBackgroundPolicy {
    /** A manual recognizer must not compete with the background wake-word service for the microphone. */
    fun shouldStartManualCapture(backgroundVoiceEnabled: Boolean): Boolean = !backgroundVoiceEnabled

    /** A sticky Android service restart must not override an explicit user stop. */
    fun shouldAcceptServiceStart(enabled: Boolean): Boolean = enabled

    /** Android 14+ forbids microphone foreground-service starts from BOOT_COMPLETED. */
    fun shouldResumeAfterBoot(
        apiLevel: Int,
        enabled: Boolean,
        microphoneGranted: Boolean,
        ownerProfileAvailable: Boolean,
        notificationPermissionRequired: Boolean,
        notificationGranted: Boolean,
        notificationVisible: Boolean = true
    ): Boolean =
        apiLevel < 34 &&
            enabled &&
            microphoneGranted &&
            ownerProfileAvailable &&
            notificationVisible &&
            (!notificationPermissionRequired || notificationGranted)

    fun shouldAutoStart(
        enabled: Boolean,
        unlocked: Boolean,
        microphoneGranted: Boolean,
        microphonePrompted: Boolean,
        notificationPermissionRequired: Boolean,
        notificationGranted: Boolean,
        ownerProfileAvailable: Boolean = true,
        notificationVisible: Boolean = true
    ): Boolean =
        enabled &&
            ownerProfileAvailable &&
            unlocked &&
            (microphoneGranted || !microphonePrompted) &&
            notificationVisible &&
            (!notificationPermissionRequired || notificationGranted)
}
