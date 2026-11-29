package com.idraak.quantum.core

import java.util.Locale

/** Recognizes explicit requests to select the logical line containing the text cursor. */
object SelectLineCommandParser {
    fun matches(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return text in setOf(
            "select line", "select current line", "highlight this line",
            "موجودہ سطر منتخب کرو", "یہ سطر منتخب کرو", "اس لائن کو منتخب کرو",
            "वर्तमान पंक्ति चुनो", "यह लाइन चुनो", "इस पंक्ति को चुनो"
        )
    }
}
