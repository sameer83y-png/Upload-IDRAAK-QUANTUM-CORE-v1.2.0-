package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityActionPolicyTest {
    @Test
    fun consequentialEnglishActionsRequireConfirmation() {
        listOf("Subscribe", "Send message", "Post", "Delete", "Remove", "Block", "Report", "Buy", "Purchase", "Unsubscribe")
            .forEach { assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it)) }
    }

    @Test
    fun consequentialUrduActionsRequireConfirmation() {
        listOf("سبسکرائب کرو", "پیغام بھیج", "شائع کرو", "حذف کرو", "مٹاؤ", "خرید", "ادائیگی", "بلاک", "رپورٹ").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
    }

    @Test
    fun consequentialHindiActionsRequireConfirmation() {
        listOf("सब्सक्राइब करो", "भेजो", "पोस्ट", "हटाओ", "डिलीट", "खरीद", "भुगतान", "ब्लॉक", "रिपोर्ट").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
    }

    @Test
    fun explicitVoiceRequestsForReversibleSocialReactionsDoNotNeedExtraConfirmation() {
        listOf("Like", "Follow", "لائک کرو", "فالو کرو", "پسند کرو").forEach {
            assertFalse("$it should not need a second confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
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
