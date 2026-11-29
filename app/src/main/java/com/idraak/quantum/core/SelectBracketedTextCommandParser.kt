package com.idraak.quantum.core

import java.util.Locale

/** Recognizes explicit requests to select text inside (), [] or {} at the cursor. */
object SelectBracketedTextCommandParser {
    fun matches(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return text in setOf(
            "select bracketed text", "select text in brackets", "select inside brackets",
            "select text inside parentheses", "select text inside square brackets",
            "select text inside braces", "highlight bracketed text",
            "قوسین کے اندر متن منتخب کرو", "بریکٹ کے اندر متن منتخب کرو",
            "قوسین والا متن منتخب کرو", "قوسین کے اندر کی عبارت چنو",
            "कोष्ठक के अंदर का पाठ चुनो", "ब्रैकेट के अंदर का टेक्स्ट चुनो"
        )
    }
}
