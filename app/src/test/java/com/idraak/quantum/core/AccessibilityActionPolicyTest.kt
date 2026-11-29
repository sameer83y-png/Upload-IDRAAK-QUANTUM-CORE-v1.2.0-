package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityActionPolicyTest {
    @Test
    fun sensitiveEnglishActionsRequireConfirmation() {
        listOf("Like", "Subscribe", "Follow", "Send message", "Post", "Delete", "Remove", "Block", "Report", "Buy", "Purchase", "Unsubscribe")
            .forEach { assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it)) }
    }

    @Test
    fun sensitiveUrduActionsRequireConfirmation() {
        listOf("لائک کرو", "فالو کرو", "پیغام بھیج", "شائع کرو", "حذف کرو", "مٹاؤ", "خرید", "ادائیگی", "بلاک", "رپورٹ").forEach {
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
