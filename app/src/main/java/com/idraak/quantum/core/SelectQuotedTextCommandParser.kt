package com.idraak.quantum.core

import java.util.Locale

/** Recognizes explicit requests to select text inside quotation marks at the cursor. */
object SelectQuotedTextCommandParser {
    fun matches(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return text in setOf(
            "select quoted text", "select text in quotes", "select inside quotes",
            "highlight quoted text", "select quotation",
            "اقتباس کے اندر کا متن منتخب کرو", "اقتباس منتخب کرو",
            "واوین کے اندر متن منتخب کرو", "نقل شدہ عبارت منتخب کرو",
            "उद्धरण के अंदर का पाठ चुनो", "उद्धृत पाठ चुनो"
        )
    }
}
