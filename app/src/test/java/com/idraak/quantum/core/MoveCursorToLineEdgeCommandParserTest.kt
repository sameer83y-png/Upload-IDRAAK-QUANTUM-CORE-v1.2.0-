package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCursorToLineEdgeCommandParserTest {
    @Test fun recognizesLineStartInSupportedLanguages() {
        assertEquals(LineEdgePosition.START, MoveCursorToLineEdgeCommandParser.parse("move cursor to start of line"))
        assertEquals(LineEdgePosition.START, MoveCursorToLineEdgeCommandParser.parse("کرسر سطر کے شروع میں لے جاؤ"))
        assertEquals(LineEdgePosition.START, MoveCursorToLineEdgeCommandParser.parse("लाइन की शुरुआत में जाओ"))
    }

    @Test fun recognizesLineEndInSupportedLanguages() {
        assertEquals(LineEdgePosition.END, MoveCursorToLineEdgeCommandParser.parse("move cursor to end of line."))
        assertEquals(LineEdgePosition.END, MoveCursorToLineEdgeCommandParser.parse("کرسر سطر کے آخر میں لے جاؤ"))
        assertEquals(LineEdgePosition.END, MoveCursorToLineEdgeCommandParser.parse("लाइन के अंत में जाओ"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(MoveCursorToLineEdgeCommandParser.parse("move cursor to start"))
        assertNull(MoveCursorToLineEdgeCommandParser.parse("select current line"))
        assertNull(MoveCursorToLineEdgeCommandParser.parse("delete line"))
    }
}
