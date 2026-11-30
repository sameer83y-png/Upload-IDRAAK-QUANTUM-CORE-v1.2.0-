package com.idraak.quantum.core

/** Conservatively excludes credentials and financial alerts from notification storage. */
object NotificationPrivacyPolicy {
    private val sensitive = Regex(
        """(?i)(\b(otp|one[- ]time password|verification code|passcode|password|pin|upi pin|cvv|cvc|account number|card number|transaction id)\b|(?:₹|rs\.?\s*)\s*[\d,]+|payment\s+(?:successful|failed|received|sent)|bank\s+(?:alert|account|balance)|\b\d{4,8}\b)"""
    )

    fun sanitize(value: String): String? {
        val clean = value.replace(Regex("\\s+"), " ").trim().take(500)
        if (clean.isBlank()) return ""
        if (sensitive.containsMatchIn(clean)) return null
        return clean
    }
}
