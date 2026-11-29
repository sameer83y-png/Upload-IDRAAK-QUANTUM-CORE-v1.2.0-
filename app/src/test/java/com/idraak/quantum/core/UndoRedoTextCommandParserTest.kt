package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UndoRedoTextCommandParserTest {
    @Test fun parsesUndoCommandsInSupportedLanguages() {
        assertEquals(TextHistoryAction.UNDO, UndoRedoTextCommandParser.parse("undo"))
        assertEquals(TextHistoryAction.UNDO, UndoRedoTextCommandParser.parse("Undo last change!"))
        assertEquals(TextHistoryAction.UNDO, UndoRedoTextCommandParser.parse("متن واپس کرو"))
        assertEquals(TextHistoryAction.UNDO, UndoRedoTextCommandParser.parse("آخری تبدیلی واپس کرو"))
        assertEquals(TextHistoryAction.UNDO, UndoRedoTextCommandParser.parse("पिछला बदलाव वापस करो"))
        assertEquals(TextHistoryAction.UNDO, UndoRedoTextCommandParser.parse("pichla badlav wapas karo"))
    }

    @Test fun parsesRedoCommandsInSupportedLanguages() {
        assertEquals(TextHistoryAction.REDO, UndoRedoTextCommandParser.parse("redo"))
        assertEquals(TextHistoryAction.REDO, UndoRedoTextCommandParser.parse("redo last edit"))
        assertEquals(TextHistoryAction.REDO, UndoRedoTextCommandParser.parse("تبدیلی دوبارہ کرو"))
        assertEquals(TextHistoryAction.REDO, UndoRedoTextCommandParser.parse("دوبارہ لاگو کرو"))
        assertEquals(TextHistoryAction.REDO, UndoRedoTextCommandParser.parse("बदलाव दोहराओ"))
        assertEquals(TextHistoryAction.REDO, UndoRedoTextCommandParser.parse("dobara lagu karo"))
    }

    @Test fun ignoresUnrelatedOrAmbiguousCommands() {
        assertNull(UndoRedoTextCommandParser.parse(""))
        assertNull(UndoRedoTextCommandParser.parse("change the text"))
        assertNull(UndoRedoTextCommandParser.parse("tap undo settings"))
    }
}
