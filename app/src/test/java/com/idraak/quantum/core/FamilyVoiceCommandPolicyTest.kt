package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyVoiceCommandPolicyTest {
    @Test
    fun appOpeningRequiresTheMembersOpenAppsPermission() {
        assertTrue(
            FamilyVoiceCommandPolicy.isAllowed(
                "یوٹیوب کھولو",
                FamilyVoicePermissions(openApps = true)
            )
        )
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "یوٹیوب کھولو",
                FamilyVoicePermissions(openApps = false)
            )
        )
    }

    @Test
    fun callsRequireTheMembersCallsPermission() {
        assertTrue(
            FamilyVoiceCommandPolicy.isAllowed(
                "کال کرو 9876543210",
                FamilyVoicePermissions(calls = true)
            )
        )
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "کال کرو 9876543210",
                FamilyVoicePermissions(calls = false)
            )
        )
    }

    @Test
    fun alarmsAndVolumeUseTheirOwnIndependentPermissions() {
        assertTrue(
            FamilyVoiceCommandPolicy.isAllowed(
                "الارم کھولو",
                FamilyVoicePermissions(alarmsAndReminders = true)
            )
        )
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "الارم کھولو",
                FamilyVoicePermissions(alarmsAndReminders = false)
            )
        )
        assertTrue(
            FamilyVoiceCommandPolicy.isAllowed(
                "آواز بڑھاؤ",
                FamilyVoicePermissions(volumeControl = true)
            )
        )
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "آواز بڑھاؤ",
                FamilyVoicePermissions(volumeControl = false)
            )
        )
    }

    @Test
    fun ordinaryConversationRequiresConversationPermission() {
        assertTrue(
            FamilyVoiceCommandPolicy.isAllowed(
                "آپ کیسے ہیں",
                FamilyVoicePermissions(conversations = true)
            )
        )
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "آپ کیسے ہیں",
                FamilyVoicePermissions(conversations = false)
            )
        )
    }

    @Test
    fun settingsAndSensitiveActionsRemainOwnerOnly() {
        val allFamilyPermissions = FamilyVoicePermissions(
            openApps = true,
            calls = true,
            alarmsAndReminders = true,
            volumeControl = true,
            conversations = true
        )
        assertFalse(FamilyVoiceCommandPolicy.isAllowed("سیٹنگز کھولو", allFamilyPermissions))
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "یوٹیوب کھولو پھر سیٹنگز کھولو",
                allFamilyPermissions
            )
        )
    }

    @Test
    fun androidPermissionAndSystemSettingsRemainOwnerOnlyEvenWithAllFamilyGrants() {
        val allFamilyPermissions = FamilyVoicePermissions(
            openApps = true,
            calls = true,
            alarmsAndReminders = true,
            volumeControl = true,
            conversations = true
        )
        listOf(
            "Accessibility settings کھولو",
            "Notification Access settings کھولو",
            "App permissions کھولو",
            "WiFi settings کھولو",
            "Bluetooth settings کھولو",
            "Display settings کھولو",
            "Sound settings کھولو",
            "Battery settings کھولو"
        ).forEach { command ->
            assertFalse(
                "Family member must not control system permission/settings: $command",
                FamilyVoiceCommandPolicy.isAllowed(command, allFamilyPermissions)
            )
        }
    }

    @Test
    fun mixedSequenceIsDeniedWhenAnyStepLacksItsOwnPermission() {
        val appsOnly = FamilyVoicePermissions(openApps = true)
        assertTrue(
            FamilyVoiceCommandPolicy.isAllowed(
                "یوٹیوب کھولو پھر یوٹیوب کھولو",
                appsOnly
            )
        )
        assertFalse(
            FamilyVoiceCommandPolicy.isAllowed(
                "یوٹیوب کھولو پھر آواز بڑھاؤ",
                appsOnly
            )
        )
    }

    @Test
    fun blankAndUnsupportedCommandsFailClosed() {
        val allFamilyPermissions = FamilyVoicePermissions(
            openApps = true,
            calls = true,
            alarmsAndReminders = true,
            volumeControl = true,
            conversations = true
        )
        assertFalse(FamilyVoiceCommandPolicy.isAllowed("", allFamilyPermissions))
        assertFalse(FamilyVoiceCommandPolicy.isAllowed("کوئی نامعلوم کام کرو", allFamilyPermissions))
    }
}
