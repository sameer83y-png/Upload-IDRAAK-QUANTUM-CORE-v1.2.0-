package com.idraak.quantum.core

/** Identifies screen actions that must never run without an explicit confirmation. */
internal object AccessibilityActionPolicy {
    // A direct spoken request to like or follow is sufficient authorization for
    // these reversible, low-impact actions. Keep confirmation for publishing,
    // messaging, destructive actions, account blocking/reporting, and purchases.
    private val sensitiveEnglishTerms = Regex(
        "(?i)\\b(subscribe|send|post|publish|delete|remove|block|report|buy|purchase|pay|unsubscribe)\\b"
    )
    private val sensitiveUrduTerms = listOf(
        "سبسکرائب", "بھیج", "شائع", "حذف", "مٹاؤ",
        "خرید", "ادائیگی", "بلاک", "رپورٹ"
    )
    private val sensitiveHindiTerms = listOf(
        "सब्सक्राइब", "अनसब्सक्राइब", "भेज", "पोस्ट", "प्रकाशित",
        "हटाओ", "हटाएँ", "मिटाओ", "डिलीट", "खरीद", "भुगतान",
        "पेमेंट", "ब्लॉक", "रिपोर्ट"
    )

    fun requiresConfirmation(target: String): Boolean {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) return false
        return sensitiveEnglishTerms.containsMatchIn(cleanTarget) ||
            sensitiveUrduTerms.any { cleanTarget.contains(it, ignoreCase = true) } ||
            sensitiveHindiTerms.any { cleanTarget.contains(it, ignoreCase = true) }
    }
}
