package com.idraak.quantum.core

import java.util.Locale

enum class ParagraphCursorDirection { BACKWARD, FORWARD }

/** Recognizes explicit one-paragraph cursor movement commands. */
object MoveCursorByParagraphCommandParser {
    fun parse(raw: String): ParagraphCursorDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "move cursor to next paragraph", "move to next paragraph", "next paragraph",
            "کرسر اگلے پیراگراف پر لے جاؤ", "اگلے پیراگراف کے شروع میں جاؤ",
            "कर्सर अगले पैराग्राफ पर ले जाओ", "अगले पैराग्राफ की शुरुआत में जाओ" ->
                ParagraphCursorDirection.FORWARD

            "move cursor to previous paragraph", "move to previous paragraph", "previous paragraph",
            "کرسر پچھلے پیراگراف پر لے جاؤ", "پچھلے پیراگراف کے شروع میں جاؤ",
            "कर्सर पिछले पैराग्राफ पर ले जाओ", "पिछले पैराग्राफ की शुरुआत में जाओ" ->
                ParagraphCursorDirection.BACKWARD

            else -> null
        }
    }
}
