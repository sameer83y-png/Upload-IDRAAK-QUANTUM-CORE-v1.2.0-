package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyVoicePermissionsDefaultsTest {
    @Test
    fun newFamilyMemberCanConverseButCannotRunPhoneActionsByDefault() {
        val permissions = FamilyVoicePermissions()

        assertTrue(permissions.conversations)
        assertFalse(permissions.openApps)
        assertFalse(permissions.calls)
        assertFalse(permissions.alarmsAndReminders)
        assertFalse(permissions.volumeControl)
    }

    @Test
    fun ownerCanExplicitlyGrantEachPhoneActionWithoutEnablingOtherActions() {
        val permissions = FamilyVoicePermissions(openApps = true)

        assertTrue(permissions.openApps)
        assertTrue(permissions.conversations)
        assertFalse(permissions.calls)
        assertFalse(permissions.alarmsAndReminders)
        assertFalse(permissions.volumeControl)
    }

    @Test
    fun ownerCanDisableConversationIndependently() {
        val permissions = FamilyVoicePermissions(conversations = false)

        assertFalse(permissions.conversations)
        assertFalse(permissions.openApps)
        assertFalse(permissions.calls)
        assertFalse(permissions.alarmsAndReminders)
        assertFalse(permissions.volumeControl)
    }
}
