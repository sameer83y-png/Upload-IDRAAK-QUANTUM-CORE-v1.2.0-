package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectAdjacentSentenceCommandParserTest {
    @Test fun recognizesForwardSelection() {
        assertEquals(AdjacentSentenceDirection.FORWARD, SelectAdjacentSentenceCommandParser.parse("select next sentence"))
        assertEquals(AdjacentSentenceDirection.FORWARD, SelectAdjacentSentenceCommandParser.parse("اگلا جملہ منتخب کرو"))
        assertEquals(AdjacentSentenceDirection.FORWARD, SelectAdjacentSentenceCommandParser.parse("अगला वाक्य चुनो"))
    }

    @Test fun recognizesBackwardSelection() {
        assertEquals(AdjacentSentenceDirection.BACKWARD, SelectAdjacentSentenceCommandParser.parse("select previous sentence"))
        assertEquals(AdjacentSentenceDirection.BACKWARD, SelectAdjacentSentenceCommandParser.parse("پچھلا جملہ منتخب کرو"))
        assertEquals(AdjacentSentenceDirection.BACKWARD, SelectAdjacentSentenceCommandParser.parse("पिछला वाक्य चुनो"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(SelectAdjacentSentenceCommandParser.parse("select current sentence"))
        assertNull(SelectAdjacentSentenceCommandParser.parse("select next word"))
        assertNull(SelectAdjacentSentenceCommandParser.parse("delete sentence"))
    }
}
