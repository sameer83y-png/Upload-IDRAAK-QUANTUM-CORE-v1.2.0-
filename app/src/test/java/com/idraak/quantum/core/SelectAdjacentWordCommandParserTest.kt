package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectAdjacentWordCommandParserTest {
    @Test fun recognizesForwardSelection() {
        assertEquals(AdjacentWordDirection.FORWARD, SelectAdjacentWordCommandParser.parse("select next word"))
        assertEquals(AdjacentWordDirection.FORWARD, SelectAdjacentWordCommandParser.parse("اگلا لفظ منتخب کرو"))
    }

    @Test fun recognizesBackwardSelection() {
        assertEquals(AdjacentWordDirection.BACKWARD, SelectAdjacentWordCommandParser.parse("select previous word"))
        assertEquals(AdjacentWordDirection.BACKWARD, SelectAdjacentWordCommandParser.parse("پچھلا لفظ منتخب کرو"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(SelectAdjacentWordCommandParser.parse("move cursor one word left"))
        assertNull(SelectAdjacentWordCommandParser.parse("select current word"))
    }
}
