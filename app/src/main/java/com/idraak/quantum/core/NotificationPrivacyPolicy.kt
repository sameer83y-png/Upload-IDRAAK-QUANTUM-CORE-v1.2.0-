package com.idraak.quantum.core

/** Conservatively excludes credentials and financial alerts from notification storage. */
object NotificationPrivacyPolicy {
    private val sensitive = Regex(
        """(?i)(\b(otp|one[- ]time password|verification code|passcode|password|pin|upi pin|cvv|cvc|account number|card number|transaction id|bank|payment|balance|debit|credit)\b|(?:₹|rs\.?\s*)\s*[\d,]+|payment\s+(?:successful|failed|received|sent)|bank\s+(?:alert|account|balance)|\b\d{4,8}\b|ओटीपी|वन[- ]टाइम पासवर्ड|सत्यापन कोड|पासवर्ड|पिन|खाता संख्या|कार्ड नंबर|लेनदेन|बैंक|भुगतान|यूपीआई|او ٹی پی|تصدیقی کوڈ|پاس ورڈ|پن|اکاؤنٹ نمبر|کارڈ نمبر|لین دین|بینک|ادائیگی|یو پی آئی|पासकोड|सुरक्षा कोड|गोपनीय कोड|बैंक|भुगतान|यूपीआई|डेबिट|क्रेडिट|खाता|कार्ड|लेनदेन|बैलेंस)"""
    )

    fun sanitize(value: String): String? {
        val clean = value.replace(Regex("\\s+"), " ").trim().take(500)
        if (clean.isBlank()) return ""
        if (sensitive.containsMatchIn(clean)) return null
        return clean
    }
}
