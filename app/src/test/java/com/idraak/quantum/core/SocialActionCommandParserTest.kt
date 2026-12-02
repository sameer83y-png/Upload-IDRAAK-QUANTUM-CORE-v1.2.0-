package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SocialActionCommandParserTest {
    @Test
    fun recognizesExplicitEnglishAndRomanUrduLikeCommands() {
        listOf("like", "Like this video", "like it", "isko like karo", "like kar do")
            .forEach { assertEquals("Like", SocialActionCommandParser.parse(it)) }
    }

    @Test
    fun recognizesExplicitUrduLikeCommands() {
        listOf("لائک کرو", "اس ویڈیو کو لائک کرو", "اسے پسند کرو")
            .forEach { assertEquals("Like", SocialActionCommandParser.parse(it)) }
    }

    @Test
    fun recognizesFollowCommands() {
        listOf("follow", "follow this account", "isko follow karo", "اس اکاؤنٹ کو فالو کرو")
            .forEach { assertEquals("Follow", SocialActionCommandParser.parse(it)) }
    }

    @Test
    fun recognizesHindiScriptSocialCommands() {
        assertEquals("Like", SocialActionCommandParser.parse("इस वीडियो को लाइक करो"))
        assertEquals("Follow", SocialActionCommandParser.parse("इसे फॉलो करो"))
        assertEquals("Subscribe", SocialActionCommandParser.parse("इस चैनल को सब्सक्राइब करो"))
    }

    @Test
    fun recognizesSubscribeCommands() {
        listOf("subscribe", "subscribe to this channel", "سبسکرائب کرو")
            .forEach { assertEquals("Subscribe", SocialActionCommandParser.parse(it)) }
    }

    @Test
    fun normalizesPunctuationAndWhitespace() {
        assertEquals("Like", SocialActionCommandParser.parse("  لائک   کرو۔ "))
        assertEquals("Follow", SocialActionCommandParser.parse("FOLLOW THIS!"))
    }

    @Test
    fun doesNotTreatOrdinaryConversationAsAnAction() {
        assertNull(SocialActionCommandParser.parse("I like this video"))
        assertNull(SocialActionCommandParser.parse("please follow up tomorrow"))
        assertNull(SocialActionCommandParser.parse("tell me about subscriptions"))
    }
}
