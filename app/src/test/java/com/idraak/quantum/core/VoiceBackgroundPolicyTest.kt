package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBackgroundPolicyTest {
    @Test
    fun manualCaptureIsBlockedWhileBackgroundVoiceOwnsTheMicrophone() {
        assertFalse(VoiceBackgroundPolicy.shouldStartManualCapture(backgroundVoiceEnabled = true))
        assertTrue(VoiceBackgroundPolicy.shouldStartManualCapture(backgroundVoiceEnabled = false))
    }

    @Test
    fun explicitStopBlocksAnAndroidStickyServiceRestart() {
        assertFalse(VoiceBackgroundPolicy.shouldAcceptServiceStart(enabled = false))
        assertTrue(VoiceBackgroundPolicy.shouldAcceptServiceStart(enabled = true))
    }

    @Test
    fun backgroundListeningRequiresExplicitOptIn() {
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = false,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = false,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
    }

    @Test
    fun autoStartsWhenEnabledAndAllRequiredConditionsAreMet() {
        assertTrue(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = false,
                notificationPermissionRequired = true,
                notificationGranted = true
            )
        )
    }

    @Test
    fun explicitStopAlwaysPreventsAutomaticRestart() {
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = false,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = false,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
    }

    @Test
    fun lockedScreenAndPreviouslyDeniedMicrophonePermissionPreventAutoStart() {
        val base = mapOf(
            "enabled" to true,
            "unlocked" to true,
            "microphoneGranted" to true,
            "notificationPermissionRequired" to false,
            "notificationGranted" to false
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = base.getValue("enabled"),
                unlocked = false,
                microphoneGranted = base.getValue("microphoneGranted"),
                microphonePrompted = false,
                notificationPermissionRequired = base.getValue("notificationPermissionRequired"),
                notificationGranted = base.getValue("notificationGranted")
            )
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = false,
                microphonePrompted = true,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
    }

    @Test
    fun afterExplicitOptInItRequestsMicrophoneOnceAndDoesNotRepeatAfterDenial() {
        assertTrue(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = false,
                microphonePrompted = false,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = false,
                microphonePrompted = true,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
        assertTrue(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = true,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
    }

    @Test
    fun backgroundListeningRequiresAnEnrolledOwnerProfile() {
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = true,
                notificationPermissionRequired = false,
                notificationGranted = false,
                ownerProfileAvailable = false
            )
        )
    }

    @Test
    fun bootResumeRequiresOptInProfilePermissionsAndPreAndroid14() {
        assertTrue(
            VoiceBackgroundPolicy.shouldResumeAfterBoot(
                apiLevel = 28,
                enabled = true,
                microphoneGranted = true,
                ownerProfileAvailable = true,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldResumeAfterBoot(
                apiLevel = 34,
                enabled = true,
                microphoneGranted = true,
                ownerProfileAvailable = true,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldResumeAfterBoot(
                apiLevel = 28,
                enabled = true,
                microphoneGranted = true,
                ownerProfileAvailable = false,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldResumeAfterBoot(
                apiLevel = 33,
                enabled = true,
                microphoneGranted = true,
                ownerProfileAvailable = true,
                notificationPermissionRequired = true,
                notificationGranted = false
            )
        )
    }

    @Test
    fun disabledForegroundNotificationBlocksBackgroundListeningOnAndroid9Too() {
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = true,
                notificationPermissionRequired = false,
                notificationGranted = false,
                notificationVisible = false
            )
        )
        assertFalse(
            VoiceBackgroundPolicy.shouldResumeAfterBoot(
                apiLevel = 28,
                enabled = true,
                microphoneGranted = true,
                ownerProfileAvailable = true,
                notificationPermissionRequired = false,
                notificationGranted = false,
                notificationVisible = false
            )
        )
    }

    @Test
    fun missingAndroid13NotificationPermissionBlocksOnlyWhenRequired() {
        assertFalse(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = false,
                notificationPermissionRequired = true,
                notificationGranted = false
            )
        )
        assertTrue(
            VoiceBackgroundPolicy.shouldAutoStart(
                enabled = true,
                unlocked = true,
                microphoneGranted = true,
                microphonePrompted = false,
                notificationPermissionRequired = false,
                notificationGranted = false
            )
        )
    }
}
