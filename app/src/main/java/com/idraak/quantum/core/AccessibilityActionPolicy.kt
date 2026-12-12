package com.idraak.quantum.core

/** Identifies screen actions that must never run without an explicit confirmation. */
internal object AccessibilityActionPolicy {
    // Like/follow are reversible low-impact actions. Confirmation is required for
    // messaging, publishing, submitting forms, account changes, permissions, and money.
    private val sensitiveEnglishTerms = Regex(
        "(?i)\\b(subscribe|send|post|publish|delete|remove|block|report|buy|purchase|pay|unsubscribe|submit|confirm|approve|accept|transfer|withdraw|deposit|checkout|order|reset|disable|enable|grant|revoke|allow|deny|save|update|continue|next|done|ok(?:ay)?|yes|agree|proceed|finish|complete|sign[ -]?in|log[ -]?in)\\b"
    )
    private val sensitiveUrduTerms = listOf(
        "سبسکرائب", "بھیج", "شائع", "حذف", "مٹاؤ",
        "خرید", "ادائیگی", "بلاک", "رپورٹ", "تصدیق",
        "منظور", "منتقل", "جمع", "نکال", "محفوظ",
        "اجازت", "منسوخ", "ری سیٹ", "تبدیل", "جاری", "آگے", "ہاں", "جی ہاں", "قبول", "متفق", "مکمل", "اگلا", "ٹھیک"
    )
    private val sensitiveHindiTerms = listOf(
        "सब्सक्राइब", "अनसब्सक्राइब", "भेज", "पोस्ट", "प्रकाशित",
        "हटाओ", "हटाएँ", "मिटाओ", "डिलीट", "खरीद", "भुगतान",
        "पेमेंट", "ब्लॉक", "रिपोर्ट", "पुष्टि", "मंजूर",
        "जमा", "निकाल", "स्थानांतरित", "सेव", "रीसेट",
        "अनुमति", "स्वीकार", "अस्वीकार", "आगे", "जारी", "हाँ", "ठीक", "अगला", "सहमत", "पूरा"
    )

    fun requiresConfirmation(target: String): Boolean {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) return false
        return sensitiveEnglishTerms.containsMatchIn(cleanTarget) ||
            sensitiveUrduTerms.any { cleanTarget.contains(it, ignoreCase = true) } ||
            sensitiveHindiTerms.any { cleanTarget.contains(it, ignoreCase = true) }
    }
}
