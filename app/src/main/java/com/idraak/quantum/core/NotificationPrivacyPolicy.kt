package com.idraak.quantum.core

/** Conservatively excludes credentials and financial alerts from notification storage. */
object NotificationPrivacyPolicy {
    private val sensitive = Regex(
        """(?i)(\b(otp|one[- ]time password|verification code|passcode|password|pin|upi pin|cvv|cvc|account number|card number|transaction id|bank|payment|balance|debit|credit|\u0913\u091f\u0940\u092a\u0940|\u0935\u0928[- ]\u091f\u093e\u0907\u092e \u092a\u093e\u0938\u0935\u0930\u094d\u0921|\u0938\u0924\u094d\u092f\u093e\u092a\u0928 \u0915\u094b\u0921|\u092a\u093e\u0938\u0935\u0930\u094d\u0921|\u092a\u093f\u0928|\u0916\u093e\u0924\u093e \u0938\u0902\u0916\u094d\u092f\u093e|\u0915\u093e\u0930\u094d\u0921 \u0928\u0902\u092c\u0930|\u0932\u0947\u0928\u0926\u0947\u0928|\u092c\u0948\u0902\u0915|\u092d\u0941\u0917\u0924\u093e\u0928|\u092f\u0942\u092a\u0940\u0906\u0908|\u0627\u0648 \u0679\u06cc \u067e\u06cc|\u062a\u0635\u062f\u06cc\u0642\u06cc \u06a9\u0648\u0688|\u067e\u0627\u0633 \u0648\u0631\u0688|\u067e\u0646|\u0627\u06a9\u0627\u0624\u0646\u0679 \u0646\u0645\u0628\u0631|\u06a9\u0627\u0631\u0688 \u0646\u0645\u0628\u0631|\u0644\u06cc\u0646 \u062f\u06cc\u0646|\u0628\u06cc\u0646\u06a9|\u0627\u062f\u0627\u0626\u06cc|\u06cc\u0648 \u067e\u06cc \u0622\u0626\u06cc)\b|(?:₹|rs\\.?\\s*)\\s*[\\d,]+|payment\\s+(?:successful|failed|received|sent)|bank\\s+(?:alert|account|balance)|\\b\\d{4,8}\\b)"""
    )

    fun sanitize(value: String): String? {
        val clean = value.replace(Regex("\\s+"), " ").trim().take(500)
        if (clean.isBlank()) return ""
        if (sensitive.containsMatchIn(clean)) return null
        return clean
    }
}
