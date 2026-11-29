package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCursorByParagraphCommandParserTest {
    @Test fun recognizesNextParagraphInSupportedLanguages() {
        assertEquals(ParagraphCursorDirection.FORWARD, MoveCursorByParagraphCommandParser.parse("move cursor to next paragraph"))
        assertEquals(ParagraphCursorDirection.FORWARD, MoveCursorByParagraphCommandParser.parse("کرسر اگلے پیراگراف پر لے جاؤ"))
        assertEquals(ParagraphCursorDirection.FORWARD, MoveCursorByParagraphCommandParser.parse("अगले पैराग्राफ की शुरुआत में जाओ"))
    }

    @Test fun recognizesPreviousParagraphInSupportedLanguages() {
        assertEquals(ParagraphCursorDirection.BACKWARD, MoveCursorByParagraphCommandParser.parse("move cursor to previous paragraph."))
        assertEquals(ParagraphCursorDirection.BACKWARD, MoveCursorByParagraphCommandParser.parse("کرسر پچھلے پیراگراف پر لے جاؤ"))
        assertEquals(ParagraphCursorDirection.BACKWARD, MoveCursorByParagraphCommandParser.parse("कर्सर पिछले पैराग्राफ पर ले जाओ"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(MoveCursorByParagraphCommandParser.parse("select current paragraph"))
        assertNull(MoveCursorByParagraphCommandParser.parse("move cursor down one line"))
        assertNull(MoveCursorByParagraphCommandParser.parse("delete paragraph"))
    }
}
