package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectAdjacentLineCommandParserTest {
    @Test fun recognizesForwardSelection() {
        assertEquals(AdjacentLineDirection.FORWARD, SelectAdjacentLineCommandParser.parse("select next line"))
        assertEquals(AdjacentLineDirection.FORWARD, SelectAdjacentLineCommandParser.parse("اگلی سطر منتخب کرو"))
        assertEquals(AdjacentLineDirection.FORWARD, SelectAdjacentLineCommandParser.parse("अगली पंक्ति चुनो"))
    }

    @Test fun recognizesBackwardSelection() {
        assertEquals(AdjacentLineDirection.BACKWARD, SelectAdjacentLineCommandParser.parse("select previous line"))
        assertEquals(AdjacentLineDirection.BACKWARD, SelectAdjacentLineCommandParser.parse("پچھلی سطر منتخب کرو"))
        assertEquals(AdjacentLineDirection.BACKWARD, SelectAdjacentLineCommandParser.parse("पिछली पंक्ति चुनो"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(SelectAdjacentLineCommandParser.parse("select current line"))
        assertNull(SelectAdjacentLineCommandParser.parse("select next paragraph"))
        assertNull(SelectAdjacentLineCommandParser.parse("delete line"))
    }
}
