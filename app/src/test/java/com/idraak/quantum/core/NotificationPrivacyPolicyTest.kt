package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPrivacyPolicyTest {
    @Test
    fun keepsOrdinaryNotificationText() {
        assertEquals("You have a new message", NotificationPrivacyPolicy.sanitize(" You have a new   message "))
    }

    @Test
    fun excludesOtpAndPaymentNotifications() {
        assertNull(NotificationPrivacyPolicy.sanitize("Your OTP is 123456"))
        assertNull(NotificationPrivacyPolicy.sanitize("Payment successful: Rs 250"))
    }

    @Test
    fun excludesHindiAndUrduCredentialNotificationsWithoutNumbers() {
        assertNull(NotificationPrivacyPolicy.sanitize("आपका ओटीपी भेजा गया"))
        assertNull(NotificationPrivacyPolicy.sanitize("آپ کا تصدیقی کوڈ موصول ہوا"))
        assertNull(NotificationPrivacyPolicy.sanitize("بینک ادائیگی کامیاب"))
    }

    @Test
    fun excludesFinancialAlertsWithoutNumericAmounts() {
        assertNull(NotificationPrivacyPolicy.sanitize("Your bank balance has changed"))
        assertNull(NotificationPrivacyPolicy.sanitize("UPI payment received"))
        assertNull(NotificationPrivacyPolicy.sanitize("आपके बैंक खाते में भुगतान आया"))
        assertNull(NotificationPrivacyPolicy.sanitize("यूपीआई भुगतान प्राप्त हुआ"))
        assertNull(NotificationPrivacyPolicy.sanitize("कार्ड लेनदेन की सूचना"))
    }

    @Test
    fun truncatesStoredText() {
        assertEquals(500, NotificationPrivacyPolicy.sanitize("a".repeat(700))?.length)
    }
    @Test
    fun blankAndWhitespaceOnlyContentIsIgnored() {
        assertEquals("", NotificationPrivacyPolicy.sanitize(""))
        assertEquals("", NotificationPrivacyPolicy.sanitize("   \\n\\t "))
    }

    @Test
    fun allowlistRejectsOwnPackageAndUnselectedPackages() {
        assertFalse(
            NotificationAppAllowlist.shouldCapture(
                "com.idraak.quantum",
                "com.idraak.quantum",
                setOf("com.example.chat")
            )
        )
        assertFalse(
            NotificationAppAllowlist.shouldCapture(
                "com.example.other",
                "com.idraak.quantum",
                setOf("com.example.chat")
            )
        )
        assertFalse(
            NotificationAppAllowlist.shouldCapture(
                "",
                "com.idraak.quantum",
                setOf("com.example.chat")
            )
        )
    }

    @Test
    fun allowlistAcceptsOnlyExplicitlySelectedExternalPackages() {
        assertTrue(
            NotificationAppAllowlist.shouldCapture(
                "com.example.chat",
                "com.idraak.quantum",
                setOf("com.example.chat")
            )
        )
    }

}
