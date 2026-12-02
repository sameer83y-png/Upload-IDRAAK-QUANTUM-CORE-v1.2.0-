package com.idraak.quantum.core

import java.util.Locale

/**
 * Recognizes short, explicit spoken social actions. Deliberately avoids broad
 * phrase matching so ordinary conversation such as "I like this video" is not
 * mistaken for an instruction to change the current account state.
 */
internal object SocialActionCommandParser {
    private val likeCommands = setOf(
        "like", "like this", "like this video", "like it",
        "like karo", "like kar do", "isko like karo", "ise like karo",
        "is video ko like karo",
        "لائک", "لائک کرو", "لائک کر دو", "اسے لائک کرو",
        "اس کو لائک کرو", "اس ویڈیو کو لائک کرو", "پسند کرو", "اسے پسند کرو",
        "लाइक", "लाइक करो", "लाइक कर दो", "इसे लाइक करो",
        "इस वीडियो को लाइक करो", "पसंद करो", "इसे पसंद करो"
    )

    private val followCommands = setOf(
        "follow", "follow this", "follow this account",
        "follow karo", "follow kar do", "isko follow karo", "ise follow karo",
        "فالو", "فالو کرو", "فالو کر دو", "اسے فالو کرو",
        "اس اکاؤنٹ کو فالو کرو",
        "फॉलो", "फॉलो करो", "फॉलो कर दो", "इसे फॉलो करो",
        "इस अकाउंट को फॉलो करो"
    )

    private val subscribeCommands = setOf(
        "subscribe", "subscribe this channel", "subscribe to this channel",
        "subscribe karo", "subscribe kar do",
        "سبسکرائب", "سبسکرائب کرو", "سبسکرائب کر دو",
        "اس چینل کو سبسکرائب کرو",
        "सब्सक्राइब", "सब्सक्राइब करो", "सब्सक्राइब कर दो",
        "इस चैनल को सब्सक्राइब करो"
    )

    /** Returns the unique visible control label to activate, or null for non-commands. */
    fun parse(raw: String): String? {
        val command = raw.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[؟?!،,۔.!]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return when (command) {
            in likeCommands -> "Like"
            in followCommands -> "Follow"
            in subscribeCommands -> "Subscribe"
            else -> null
        }
    }
}
