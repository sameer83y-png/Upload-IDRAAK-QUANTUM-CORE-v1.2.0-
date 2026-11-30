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
    fun truncatesStoredText() {
        assertEquals(500, NotificationPrivacyPolicy.sanitize("a".repeat(700))?.length)
    }
}
