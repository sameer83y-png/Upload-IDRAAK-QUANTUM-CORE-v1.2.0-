package com.idraak.quantum.core

import java.util.Locale

/** Recognizes explicit requests to repeat recent local conversation entries. */
internal object ConversationRecallPolicy {
    enum class Intent { REPEAT_ASSISTANT, REPEAT_USER }

    fun intent(raw: String): Intent? {
        val text = raw.lowercase(Locale.ROOT)
            .replace(Regex("[.!?؟،,۔।]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return when (text) {
            "repeat that", "repeat your last answer", "repeat last answer",
            "what did you just say", "say that again",
            "پچھلا جواب دوبارہ کہو", "پچھلی بات دوبارہ کہو", "دوبارہ بتاؤ",
            "ابھی کیا کہا تھا", "آپ نے کیا کہا", "وہی جواب پھر سے بتاؤ",
            "पिछला जवाब दोहराओ", "फिर से बताओ", "अभी क्या कहा था",
            "तुमने क्या कहा" -> Intent.REPEAT_ASSISTANT

            "what did i say", "repeat my last command", "what was my last request",
            "میں نے کیا کہا تھا", "میری پچھلی بات کیا تھی", "میرا پچھلا حکم بتاؤ",
            "मैंने क्या कहा था", "मेरी पिछली बात क्या थी" -> Intent.REPEAT_USER

            else -> null
        }
    }
}
