package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCursorBySentenceCommandParserTest {
    @Test fun recognizesNextSentenceInSupportedLanguages() {
        assertEquals(SentenceCursorDirection.FORWARD, MoveCursorBySentenceCommandParser.parse("move cursor to next sentence"))
        assertEquals(SentenceCursorDirection.FORWARD, MoveCursorBySentenceCommandParser.parse("کرسر اگلے جملے پر لے جاؤ"))
        assertEquals(SentenceCursorDirection.FORWARD, MoveCursorBySentenceCommandParser.parse("अगले वाक्य की शुरुआत में जाओ"))
    }

    @Test fun recognizesPreviousSentenceInSupportedLanguages() {
        assertEquals(SentenceCursorDirection.BACKWARD, MoveCursorBySentenceCommandParser.parse("move cursor to previous sentence."))
        assertEquals(SentenceCursorDirection.BACKWARD, MoveCursorBySentenceCommandParser.parse("کرسر پچھلے جملے پر لے جاؤ"))
        assertEquals(SentenceCursorDirection.BACKWARD, MoveCursorBySentenceCommandParser.parse("कर्सर पिछले वाक्य पर ले जाओ"))
    }

    @Test fun rejectsUnrelatedCommands() {
        assertNull(MoveCursorBySentenceCommandParser.parse("select current sentence"))
        assertNull(MoveCursorBySentenceCommandParser.parse("move cursor down one line"))
        assertNull(MoveCursorBySentenceCommandParser.parse("delete sentence"))
    }
}
