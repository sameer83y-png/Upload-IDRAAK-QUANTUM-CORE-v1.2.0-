package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineConversationPolicyTest {
    @Test
    fun answersCommonHowAreYouQuestionInUrdu() {
        assertEquals(
            "میں ٹھیک ہوں، شکریہ۔ آپ سنائیں، آج آپ کس بارے میں بات کرنا چاہتے ہیں؟",
            OfflineConversationPolicy.reply("آپ کیسے ہیں؟")
        )
    }

    @Test
    fun recognizesHindiAndRomanUrduDailyCheckIns() {
        val expected = OfflineConversationPolicy.reply("آپ کیسے ہیں")
        assertEquals(expected, OfflineConversationPolicy.reply("आज कैसे हो?"))
        assertEquals(expected, OfflineConversationPolicy.reply("aaj kaise ho"))
        assertEquals(expected, OfflineConversationPolicy.reply("kaisa chal raha hai"))
    }

    @Test
    fun recognizesHindiDandaAsSentencePunctuation() {
        val expected = OfflineConversationPolicy.reply("आज कैसे हो")
        assertEquals(expected, OfflineConversationPolicy.reply("आज कैसे हो।"))
    }

    @Test
    fun answersWhatAreYouDoingInUrdu() {
        assertTrue(
            OfflineConversationPolicy.reply("आप क्या कर रहे हैं")?.contains("آف لائن کاموں") == true
        )
    }

    @Test
    fun explainsCapabilitiesWithoutClaimingUnrestrictedControl() {
        val reply = OfflineConversationPolicy.reply("what can you do")
        assertTrue(reply?.contains("Android کی اجازت") == true)
    }

    @Test
    fun invitesAnOpenEndedConversation() {
        assertEquals(
            "ضرور، آپ کس موضوع پر بات کرنا چاہتے ہیں؟ میں سن رہا ہوں۔",
            OfflineConversationPolicy.reply("مجھ سے بات کرو")
        )
    }

    @Test
    fun recognizesRomanUrduIdentityQuestion() {
        assertTrue(OfflineConversationPolicy.reply("aapka naam kya hai")?.contains("ادراک") == true)
    }

    @Test
    fun answersListeningCheckInUrdu() {
        assertTrue(OfflineConversationPolicy.reply("کیا آپ سن رہے ہیں")?.contains("آپ کی بات موصول") == true)
    }

    @Test
    fun respondsSupportivelyToSadnessWithoutOverpromising() {
        assertTrue(OfflineConversationPolicy.reply("میں اداس ہوں")?.contains("توجہ سے سنوں گا") == true)
    }

    @Test
    fun offersAnOriginalShortJoke() {
        assertTrue(OfflineConversationPolicy.reply("لطیفہ سناؤ")?.contains("کمپیوٹر") == true)
    }

    @Test
    fun normalizesPunctuationAndWhitespace() {
        assertEquals(
            OfflineConversationPolicy.reply("آپ کیسے ہیں"),
            OfflineConversationPolicy.reply("  آپ   کیسے ہیں؟ ")
        )
    }

    @Test
    fun leavesUnknownConversationForClarificationOrFutureBrain() {
        assertNull(OfflineConversationPolicy.reply("tell me a completely new story"))
    }
}
