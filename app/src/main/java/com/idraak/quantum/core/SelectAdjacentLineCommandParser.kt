package com.idraak.quantum.core

import java.util.Locale

enum class AdjacentLineDirection { BACKWARD, FORWARD }

object SelectAdjacentLineCommandParser {
    fun parse(raw: String): AdjacentLineDirection? {
        val text = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔]+$"), "")
            .replace(Regex("\\s+"), " ")
        return when (text) {
            "select next line", "highlight next line", "select line below",
            "اگلی سطر منتخب کرو", "اگلی لائن منتخب کرو", "نیچے والی سطر منتخب کرو",
            "अगली पंक्ति चुनो", "अगली लाइन चुनो", "नीचे वाली पंक्ति चुनो" ->
                AdjacentLineDirection.FORWARD

            "select previous line", "highlight previous line", "select line above",
            "پچھلی سطر منتخب کرو", "پچھلی لائن منتخب کرو", "اوپر والی سطر منتخب کرو",
            "पिछली पंक्ति चुनो", "पिछली लाइन चुनो", "ऊपर वाली पंक्ति चुनो" ->
                AdjacentLineDirection.BACKWARD

            else -> null
        }
    }
}
