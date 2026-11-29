package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectQuotedTextCommandParserTest {
    @Test fun recognizesQuotedTextSelectionCommands() {
        assertTrue(SelectQuotedTextCommandParser.matches("select quoted text"))
        assertTrue(SelectQuotedTextCommandParser.matches("Select text in quotes."))
        assertTrue(SelectQuotedTextCommandParser.matches("اقتباس کے اندر کا متن منتخب کرو"))
        assertTrue(SelectQuotedTextCommandParser.matches("واوین کے اندر متن منتخب کرو"))
        assertTrue(SelectQuotedTextCommandParser.matches("उद्धरण के अंदर का पाठ चुनो"))
    }

    @Test fun rejectsUnrelatedOrAmbiguousCommands() {
        assertFalse(SelectQuotedTextCommandParser.matches("select sentence"))
        assertFalse(SelectQuotedTextCommandParser.matches("delete quoted text"))
        assertFalse(SelectQuotedTextCommandParser.matches("select all"))
    }
}
