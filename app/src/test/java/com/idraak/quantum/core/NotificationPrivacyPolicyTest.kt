package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun excludesHindiAndUrduCredentialNotifications() {
        assertNull(NotificationPrivacyPolicy.sanitize("आपका ओटीपी 123456 है"))
        assertNull(NotificationPrivacyPolicy.sanitize("آپ کا تصدیقی کوڈ 123456 ہے"))
        assertNull(NotificationPrivacyPolicy.sanitize("بینک ادائیگی کامیاب"))
    }

    @Test
    fun excludesFinancialAlertsWithoutNumericAmounts() {
        assertNull(NotificationPrivacyPolicy.sanitize("Your bank balance has changed"))
        assertNull(NotificationPrivacyPolicy.sanitize("UPI payment received"))
    }

    @Test
    fun truncatesStoredText() {
        assertEquals(500, NotificationPrivacyPolicy.sanitize("a".repeat(700))?.length)
    }
}
