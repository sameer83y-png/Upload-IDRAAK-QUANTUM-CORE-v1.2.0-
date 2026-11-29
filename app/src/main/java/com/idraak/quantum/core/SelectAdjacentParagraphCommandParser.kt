package com.idraak.quantum.core

import java.util.Locale

enum class AdjacentParagraphDirection { BACKWARD, FORWARD }

object SelectAdjacentParagraphCommandParser {
    fun parse(raw: String): AdjacentParagraphDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "select next paragraph", "highlight next paragraph", "select paragraph after cursor",
            "اگلا پیراگراف منتخب کرو", "کرسر کے آگے والا پیراگراف منتخب کرو", "اگلا پیراگراف چنو",
            "अगला पैराग्राफ चुनो", "अगला पैराग्राफ चुनिए", "कर्सर के आगे वाला पैराग्राफ चुनो" ->
                AdjacentParagraphDirection.FORWARD

            "select previous paragraph", "highlight previous paragraph", "select paragraph before cursor",
            "پچھلا پیراگراف منتخب کرو", "کرسر کے پیچھے والا پیراگراف منتخب کرو", "پچھلا پیراگراف چنو",
            "पिछला पैराग्राफ चुनो", "पिछला पैराग्राफ चुनिए", "कर्सर के पीछे वाला पैराग्राफ चुनो" ->
                AdjacentParagraphDirection.BACKWARD

            else -> null
        }
    }
}
