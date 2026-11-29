package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityActionPolicyTest {
    @Test
    fun sensitiveEnglishActionsRequireConfirmation() {
        listOf("Like", "Subscribe", "Send message", "Delete", "Purchase", "Unsubscribe")
            .forEach { assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it)) }
    }

    @Test
    fun sensitiveUrduActionsRequireConfirmation() {
        listOf("لائک کرو", "پیغام بھیج", "حذف کرو", "ادائیگی").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
    }

    @Test
    fun ordinaryNavigationAndSearchDoNotRequireConfirmation() {
        listOf("Settings", "Search", "Home", "YouTube").forEach {
            assertFalse("$it should not require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
    }

    @Test
    fun blankTargetDoesNotRequireConfirmation() {
        assertFalse(AccessibilityActionPolicy.requiresConfirmation("   "))
    }
}
