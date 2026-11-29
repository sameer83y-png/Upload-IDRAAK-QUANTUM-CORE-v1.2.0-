package com.idraak.quantum.core

import java.util.Locale

/** Recognizes explicit requests to select the paragraph containing the text cursor. */
object SelectParagraphCommandParser {
    fun matches(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return text in setOf(
            "select paragraph", "select current paragraph", "highlight this paragraph",
            "موجودہ پیراگراف منتخب کرو", "یہ پیراگراف منتخب کرو", "پیراگراف منتخب کرو",
            "वर्तमान अनुच्छेद चुनो", "यह पैराग्राफ चुनो", "अनुच्छेद चुनो"
        )
    }
}
