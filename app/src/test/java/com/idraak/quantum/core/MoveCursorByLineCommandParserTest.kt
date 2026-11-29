package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCursorByLineCommandParserTest {
    @Test fun recognizesForwardMovement() {
        assertEquals(LineMoveDirection.FORWARD, MoveCursorByLineCommandParser.parse("move to next line"))
        assertEquals(LineMoveDirection.FORWARD, MoveCursorByLineCommandParser.parse("اگلی سطر پر جاؤ"))
        assertEquals(LineMoveDirection.FORWARD, MoveCursorByLineCommandParser.parse("अगली पंक्ति पर जाओ"))
    }

    @Test fun recognizesBackwardMovement() {
        assertEquals(LineMoveDirection.BACKWARD, MoveCursorByLineCommandParser.parse("move to previous line"))
        assertEquals(LineMoveDirection.BACKWARD, MoveCursorByLineCommandParser.parse("پچھلی سطر پر جاؤ"))
        assertEquals(LineMoveDirection.BACKWARD, MoveCursorByLineCommandParser.parse("पिछली पंक्ति पर जाओ"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(MoveCursorByLineCommandParser.parse("select next line"))
        assertNull(MoveCursorByLineCommandParser.parse("move cursor one word left"))
        assertNull(MoveCursorByLineCommandParser.parse("delete line"))
    }
}
