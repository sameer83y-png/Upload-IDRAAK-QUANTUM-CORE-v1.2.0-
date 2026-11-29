package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectSentenceCommandParserTest {
    @Test fun recognizesExplicitSentenceSelectionCommands() {
        assertTrue(SelectSentenceCommandParser.matches("select sentence"))
        assertTrue(SelectSentenceCommandParser.matches("Select current sentence."))
        assertTrue(SelectSentenceCommandParser.matches("موجودہ جملہ منتخب کرو"))
        assertTrue(SelectSentenceCommandParser.matches("یہ جملہ منتخب کرو"))
        assertTrue(SelectSentenceCommandParser.matches("वर्तमान वाक्य चुनो"))
        assertTrue(SelectSentenceCommandParser.matches("यह वाक्य चुनो"))
    }

    @Test fun rejectsAmbiguousOrUnrelatedCommands() {
        assertFalse(SelectSentenceCommandParser.matches("select paragraph"))
        assertFalse(SelectSentenceCommandParser.matches("delete sentence"))
        assertFalse(SelectSentenceCommandParser.matches("select all"))
        assertFalse(SelectSentenceCommandParser.matches("select the next sentence"))
    }
}
