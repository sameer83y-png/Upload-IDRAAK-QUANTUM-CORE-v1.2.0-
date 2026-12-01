package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationRecallPolicyTest {
    @Test
    fun recognizesAssistantRecallInEnglishUrduAndHindi() {
        val expected = ConversationRecallPolicy.Intent.REPEAT_ASSISTANT
        listOf(
            "repeat that",
            "repeat your last answer",
            "پچھلا جواب دوبارہ کہو؟",
            "ابھی کیا کہا تھا",
            "पिछला जवाब दोहराओ"
        ).forEach { assertEquals(expected, ConversationRecallPolicy.intent(it)) }
    }

    @Test
    fun recognizesUserRecallSeparately() {
        val expected = ConversationRecallPolicy.Intent.REPEAT_USER
        listOf(
            "what did I say",
            "repeat my last command",
            "میں نے کیا کہا تھا",
            "मैंने क्या कहा था"
        ).forEach { assertEquals(expected, ConversationRecallPolicy.intent(it)) }
    }

    @Test
    fun doesNotTreatAmbiguousFollowUpAsARecallCommand() {
        assertNull(ConversationRecallPolicy.intent("do that again"))
        assertNull(ConversationRecallPolicy.intent("continue"))
        assertNull(ConversationRecallPolicy.intent("open the same app"))
    }
}
