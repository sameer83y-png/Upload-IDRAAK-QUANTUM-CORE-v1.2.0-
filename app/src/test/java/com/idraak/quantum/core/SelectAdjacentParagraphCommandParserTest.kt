package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectAdjacentParagraphCommandParserTest {
    @Test fun recognizesForwardSelection() {
        assertEquals(AdjacentParagraphDirection.FORWARD, SelectAdjacentParagraphCommandParser.parse("select next paragraph"))
        assertEquals(AdjacentParagraphDirection.FORWARD, SelectAdjacentParagraphCommandParser.parse("اگلا پیراگراف منتخب کرو"))
        assertEquals(AdjacentParagraphDirection.FORWARD, SelectAdjacentParagraphCommandParser.parse("अगला पैराग्राफ चुनो"))
    }

    @Test fun recognizesBackwardSelection() {
        assertEquals(AdjacentParagraphDirection.BACKWARD, SelectAdjacentParagraphCommandParser.parse("select previous paragraph"))
        assertEquals(AdjacentParagraphDirection.BACKWARD, SelectAdjacentParagraphCommandParser.parse("پچھلا پیراگراف منتخب کرو"))
        assertEquals(AdjacentParagraphDirection.BACKWARD, SelectAdjacentParagraphCommandParser.parse("पिछला पैराग्राफ चुनो"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(SelectAdjacentParagraphCommandParser.parse("select current paragraph"))
        assertNull(SelectAdjacentParagraphCommandParser.parse("select next sentence"))
        assertNull(SelectAdjacentParagraphCommandParser.parse("delete paragraph"))
    }
}
