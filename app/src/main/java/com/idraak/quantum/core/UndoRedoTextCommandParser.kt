package com.idraak.quantum.core

import java.util.Locale

enum class TextHistoryAction {
    UNDO,
    REDO
}

/** Parses explicit offline undo/redo requests for the currently focused text field. */
object UndoRedoTextCommandParser {
    fun parse(raw: String): TextHistoryAction? {
        val command = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trimEnd('.', '!', '?', '؟', '۔', '،', ',')
        return when (command) {
            "undo", "undo text", "undo last change", "undo last edit",
            "revert last change", "undo karo", "pichla badlav wapas karo",
            "متن واپس کرو", "آخری تبدیلی واپس کرو", "پچھلا عمل واپس لو",
            "پچھلی تبدیلی واپس کرو", "پچھلا بدلاؤ واپس کرو",
            "पिछला बदलाव वापस करो", "टेक्स्ट वापस करो", "पिछला संपादन वापस करो" ->
                TextHistoryAction.UNDO

            "redo", "redo text", "redo last change", "redo last edit",
            "repeat last change", "redo karo", "dobara lagu karo",
            "تبدیلی دوبارہ کرو", "آخری تبدیلی پھر سے کرو", "دوبارہ لاگو کرو",
            "تبدیلی پھر سے کرو", "بدلاؤ دوبارہ کرو",
            "बदलाव दोहराओ", "फिर से लागू करो", "आखिरी बदलाव दोहराओ" ->
                TextHistoryAction.REDO

            else -> null
        }
    }
}
