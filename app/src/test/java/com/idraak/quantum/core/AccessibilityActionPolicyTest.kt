package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityActionPolicyTest {
    @Test
    fun consequentialEnglishActionsRequireConfirmation() {
        listOf("Subscribe", "Send message", "Post", "Delete", "Remove", "Block", "Report", "Buy", "Purchase", "Unsubscribe", "Submit", "Confirm", "Approve", "Transfer", "Checkout", "Save")
            .forEach { assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it)) }
    }

    @Test
    fun consequentialUrduActionsRequireConfirmation() {
        listOf("سبسکرائب کرو", "پیغام بھیج", "شائع کرو", "حذف کرو", "مٹاؤ", "خرید", "ادائیگی", "بلاک", "رپورٹ", "رقم منتقل", "تصدیق", "محفوظ کرو").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
    }

    @Test
    fun consequentialHindiActionsRequireConfirmation() {
        listOf("सब्सक्राइब करो", "भेजो", "पोस्ट", "हटाओ", "डिलीट", "खरीद", "भुगतान", "ब्लॉक", "रिपोर्ट", "पुष्टि", "मंजूर", "रकम जमा").forEach {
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
    fun genericProceedAndAcceptButtonsRequireConfirmation() {
        listOf("Continue", "Next", "Done", "OK", "Okay", "Yes", "Agree", "Sign in", "Proceed").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
        listOf("آگے", "جاری رکھو", "ہاں", "قبول کرو").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
        listOf("आगे", "जारी रखो", "हाँ", "स्वीकार करो").forEach {
            assertTrue("$it should require confirmation", AccessibilityActionPolicy.requiresConfirmation(it))
        }
    }

    @Test
    fun blankTargetDoesNotRequireConfirmation() {
        assertFalse(AccessibilityActionPolicy.requiresConfirmation("   "))
    }
}
