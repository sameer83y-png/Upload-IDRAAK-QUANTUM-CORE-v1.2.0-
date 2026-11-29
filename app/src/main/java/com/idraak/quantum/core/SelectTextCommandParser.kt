package com.idraak.quantum.core

import java.util.Locale

/** Parses explicit requests to select one exact phrase in the focused text field. */
object SelectTextCommandParser {
    fun parse(raw: String): String? {
        val text = raw.trim().replace(Regex("\\s+"), " ")
            .replace(Regex("[.!?؟،,۔]+$"), "")
        val lower = text.lowercase(Locale.ROOT)
        val prefixes = listOf(
            "select text: ",
            "highlight text: ",
            "select phrase: ",
            "منتخب متن: ",
            "یہ عبارت منتخب کرو: ",
            "یہ متن منتخب کرو: ",
            "यह टेक्स्ट चुनो: ",
            "यह वाक्य चुनो: "
        )
        val prefix = prefixes.firstOrNull { lower.startsWith(it) } ?: return null
        var phrase = text.drop(prefix.length).trim()
        if (phrase.length >= 2) {
            val first = phrase.first()
            val last = phrase.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'') ||
                (first == '“' && last == '”') || (first == '‘' && last == '’')
            ) {
                phrase = phrase.substring(1, phrase.length - 1).trim()
            }
        }
        return phrase.takeIf { it.isNotBlank() }
    }
}
