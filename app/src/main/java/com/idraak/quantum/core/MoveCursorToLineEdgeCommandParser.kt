package com.idraak.quantum.core

import java.util.Locale

enum class LineEdgePosition { START, END }

object MoveCursorToLineEdgeCommandParser {
    fun parse(raw: String): LineEdgePosition? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "move cursor to start of line", "go to beginning of line", "line start",
            "کرسر سطر کے شروع میں لے جاؤ", "اس لائن کے آغاز میں جاؤ",
            "कर्सर को पंक्ति की शुरुआत में ले जाओ", "लाइन की शुरुआत में जाओ" ->
                LineEdgePosition.START

            "move cursor to end of line", "go to end of line", "line end",
            "کرسر سطر کے آخر میں لے جاؤ", "اس لائن کے آخر میں جاؤ",
            "कर्सर को पंक्ति के अंत में ले जाओ", "लाइन के अंत में जाओ" ->
                LineEdgePosition.END

            else -> null
        }
    }
}
