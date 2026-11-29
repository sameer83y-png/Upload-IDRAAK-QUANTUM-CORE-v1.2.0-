package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectTextCommandParserTest {
    @Test fun parsesExplicitPhraseSelectionInSupportedLanguages() {
        assertEquals("hello world", SelectTextCommandParser.parse("select text: hello world"))
        assertEquals("important phrase", SelectTextCommandParser.parse("Highlight text: \"important phrase\""))
        assertEquals("target words", SelectTextCommandParser.parse("select phrase: target words"))
        assertEquals("منتخب عبارت", SelectTextCommandParser.parse("منتخب متن: منتخب عبارت"))
        assertEquals("یہ جملہ", SelectTextCommandParser.parse("یہ عبارت منتخب کرو: یہ جملہ"))
        assertEquals("यह वाक्य", SelectTextCommandParser.parse("यह वाक्य चुनो: यह वाक्य"))
    }

    @Test fun rejectsAmbiguousOrEmptyCommands() {
        assertNull(SelectTextCommandParser.parse("select all"))
        assertNull(SelectTextCommandParser.parse("select word"))
        assertNull(SelectTextCommandParser.parse("select text:"))
        assertNull(SelectTextCommandParser.parse("tap the text"))
    }
}
