package com.idraak.quantum.core

import java.util.Locale

enum class AdjacentWordDirection { BACKWARD, FORWARD }

/** Recognizes explicit requests to select the word immediately before or after the cursor. */
object SelectAdjacentWordCommandParser {
    fun parse(raw: String): AdjacentWordDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "select next word", "highlight next word", "select word after cursor",
            "کرسر کے آگے والا لفظ منتخب کرو", "اگلا لفظ منتخب کرو",
            "کرسر سے آگے کا لفظ چنو",
            "कर्सर के आगे वाला शब्द चुनो", "अगला शब्द चुनो" ->
                AdjacentWordDirection.FORWARD

            "select previous word", "highlight previous word", "select word before cursor",
            "کرسر کے پیچھے والا لفظ منتخب کرو", "پچھلا لفظ منتخب کرو",
            "کرسر سے پہلے کا لفظ چنو",
            "कर्सर के पीछे वाला शब्द चुनो", "पिछला शब्द चुनो" ->
                AdjacentWordDirection.BACKWARD

            else -> null
        }
    }
}
