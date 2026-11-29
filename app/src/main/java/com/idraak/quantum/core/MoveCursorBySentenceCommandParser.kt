package com.idraak.quantum.core

import java.util.Locale

enum class SentenceCursorDirection { BACKWARD, FORWARD }

/** Recognizes explicit one-sentence cursor movement commands. */
object MoveCursorBySentenceCommandParser {
    fun parse(raw: String): SentenceCursorDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "move cursor to next sentence", "move to next sentence", "next sentence",
            "کرسر اگلے جملے پر لے جاؤ", "اگلے جملے کے شروع میں جاؤ",
            "कर्सर अगले वाक्य पर ले जाओ", "अगले वाक्य की शुरुआत में जाओ" ->
                SentenceCursorDirection.FORWARD

            "move cursor to previous sentence", "move to previous sentence", "previous sentence",
            "کرسر پچھلے جملے پر لے جاؤ", "پچھلے جملے کے شروع میں جاؤ",
            "कर्सर पिछले वाक्य पर ले जाओ", "पिछले वाक्य की शुरुआत में जाओ" ->
                SentenceCursorDirection.BACKWARD

            else -> null
        }
    }
}
