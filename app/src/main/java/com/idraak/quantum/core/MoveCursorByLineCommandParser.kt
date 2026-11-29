package com.idraak.quantum.core

import java.util.Locale

enum class LineMoveDirection { BACKWARD, FORWARD }

object MoveCursorByLineCommandParser {
    fun parse(raw: String): LineMoveDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "move cursor down one line", "move to next line", "cursor down",
            "اگلی سطر پر جاؤ", "کرسر اگلی لائن پر لے جاؤ", "کرسر نیچے کرو",
            "अगली पंक्ति पर जाओ", "कर्सर अगली लाइन पर ले जाओ", "कर्सर नीचे करो" ->
                LineMoveDirection.FORWARD

            "move cursor up one line", "move to previous line", "cursor up",
            "پچھلی سطر پر جاؤ", "کرسر پچھلی لائن پر لے جاؤ", "کرسر اوپر کرو",
            "पिछली पंक्ति पर जाओ", "कर्सर पिछली लाइन पर ले जाओ", "कर्सर ऊपर करो" ->
                LineMoveDirection.BACKWARD

            else -> null
        }
    }
}
