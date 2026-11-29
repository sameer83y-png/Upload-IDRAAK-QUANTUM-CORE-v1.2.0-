package com.idraak.quantum.core

import java.util.Locale

enum class AdjacentSentenceDirection { BACKWARD, FORWARD }

/** Recognizes explicit requests to select the sentence before or after the cursor. */
object SelectAdjacentSentenceCommandParser {
    fun parse(raw: String): AdjacentSentenceDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "select next sentence", "highlight next sentence", "select sentence after cursor",
            "اگلا جملہ منتخب کرو", "کرسر کے آگے والا جملہ منتخب کرو",
            "اگلا جملہ چنو", "اگلا فقرہ منتخب کرو",
            "अगला वाक्य चुनो", "अगला वाक्य चुनिए",
            "कर्सर के आगे वाला वाक्य चुनो" -> AdjacentSentenceDirection.FORWARD

            "select previous sentence", "highlight previous sentence", "select sentence before cursor",
            "پچھلا جملہ منتخب کرو", "کرسر کے پیچھے والا جملہ منتخب کرو",
            "پچھلا جملہ چنو", "پچھلا فقرہ منتخب کرو",
            "पिछला वाक्य चुनो", "पिछला वाक्य चुनिए",
            "कर्सर के पीछे वाला वाक्य चुनो" -> AdjacentSentenceDirection.BACKWARD

            else -> null
        }
    }
}
