package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectLineCommandParserTest {
    @Test fun recognizesExplicitLineSelectionCommands() {
        assertTrue(SelectLineCommandParser.matches("select line"))
        assertTrue(SelectLineCommandParser.matches("Select current line."))
        assertTrue(SelectLineCommandParser.matches("موجودہ سطر منتخب کرو"))
        assertTrue(SelectLineCommandParser.matches("یہ سطر منتخب کرو"))
        assertTrue(SelectLineCommandParser.matches("वर्तमान पंक्ति चुनो"))
        assertTrue(SelectLineCommandParser.matches("यह लाइन चुनो"))
    }

    @Test fun rejectsAmbiguousOrUnrelatedCommands() {
        assertFalse(SelectLineCommandParser.matches("select word"))
        assertFalse(SelectLineCommandParser.matches("delete line"))
        assertFalse(SelectLineCommandParser.matches("select all"))
        assertFalse(SelectLineCommandParser.matches("select the next line"))
    }
}
