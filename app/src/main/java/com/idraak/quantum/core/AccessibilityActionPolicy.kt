package com.idraak.quantum.core

/** Identifies screen actions that must never run without an explicit confirmation. */
internal object AccessibilityActionPolicy {
    private val sensitiveEnglishTerms = Regex(
        "(?i)\\b(like|subscribe|follow|send|post|publish|delete|remove|block|report|buy|purchase|pay|unsubscribe)\\b"
    )
    private val sensitiveUrduTerms = listOf(
        "پسند", "لائک", "سبسکرائب", "فالو", "بھیج", "شائع", "حذف", "مٹاؤ",
        "خرید", "ادائیگی", "بلاک", "رپورٹ"
    )

    fun requiresConfirmation(target: String): Boolean {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) return false
        return sensitiveEnglishTerms.containsMatchIn(cleanTarget) ||
            sensitiveUrduTerms.any { cleanTarget.contains(it, ignoreCase = true) }
    }
}
