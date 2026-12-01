package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun explainsCapabilitiesWithoutClaimingUnrestrictedControl() {
        val reply = OfflineConversationPolicy.reply("what can you do")
        assertEquals(true, reply?.contains("Android کی اجازت"))
    }

    @Test
    fun invitesAnOpenEndedConversation() {
        assertEquals(
            "ضرور، آپ کس موضوع پر بات کرنا چاہتے ہیں؟ میں سن رہا ہوں۔",
            OfflineConversationPolicy.reply("مجھ سے بات کرو")
        )
    }

    @Test
    fun leavesUnknownConversationForClarificationOrFutureBrain() {
        assertNull(OfflineConversationPolicy.reply("tell me a completely new story"))
    }
}
