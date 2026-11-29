package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectParagraphCommandParserTest {
    @Test fun recognizesExplicitParagraphSelectionCommands() {
        assertTrue(SelectParagraphCommandParser.matches("select paragraph"))
        assertTrue(SelectParagraphCommandParser.matches("Select current paragraph."))
        assertTrue(SelectParagraphCommandParser.matches("موجودہ پیراگراف منتخب کرو"))
        assertTrue(SelectParagraphCommandParser.matches("یہ پیراگراف منتخب کرو"))
        assertTrue(SelectParagraphCommandParser.matches("वर्तमान अनुच्छेद चुनो"))
        assertTrue(SelectParagraphCommandParser.matches("यह पैराग्राफ चुनो"))
    }

    @Test fun rejectsAmbiguousOrUnrelatedCommands() {
        assertFalse(SelectParagraphCommandParser.matches("select line"))
        assertFalse(SelectParagraphCommandParser.matches("delete paragraph"))
        assertFalse(SelectParagraphCommandParser.matches("select all"))
        assertFalse(SelectParagraphCommandParser.matches("select the next paragraph"))
    }
}
