package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectBracketedTextCommandParserTest {
    @Test fun recognizesBracketedTextSelectionCommands() {
        assertTrue(SelectBracketedTextCommandParser.matches("select bracketed text"))
        assertTrue(SelectBracketedTextCommandParser.matches("Select text in brackets."))
        assertTrue(SelectBracketedTextCommandParser.matches("select text inside parentheses"))
        assertTrue(SelectBracketedTextCommandParser.matches("قوسین کے اندر متن منتخب کرو"))
        assertTrue(SelectBracketedTextCommandParser.matches("कोष्ठक के अंदर का पाठ चुनो"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertFalse(SelectBracketedTextCommandParser.matches("select quoted text"))
        assertFalse(SelectBracketedTextCommandParser.matches("delete bracketed text"))
        assertFalse(SelectBracketedTextCommandParser.matches("select all"))
    }
}
