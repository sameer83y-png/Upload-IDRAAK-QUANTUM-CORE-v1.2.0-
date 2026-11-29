package com.idraak.quantum.core

import java.util.Locale

/** Recognizes explicit requests to select the sentence containing the text cursor. */
object SelectSentenceCommandParser {
    fun matches(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return text in setOf(
            "select sentence", "select current sentence", "highlight this sentence",
            "موجودہ جملہ منتخب کرو", "یہ جملہ منتخب کرو", "جملہ منتخب کرو",
            "वर्तमान वाक्य चुनो", "यह वाक्य चुनो", "वाक्य चुनो"
        )
    }
}
