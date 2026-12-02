package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandSequenceParserTest {
    @Test
    fun splitsExplicitEnglishSequence() {
        assertEquals(
            listOf("open YouTube", "open WhatsApp"),
            CommandSequenceParser.parse("open YouTube then open WhatsApp")
        )
        assertEquals(
            listOf("open Chrome", "open Settings"),
            CommandSequenceParser.parse("open Chrome and then open Settings")
        )
    }

    @Test
    fun splitsUrduAndHindiSequences() {
        assertEquals(
            listOf("یوٹیوب کھولو", "واٹس ایپ کھولو"),
            CommandSequenceParser.parse("یوٹیوب کھولو پھر واٹس ایپ کھولو")
        )
        assertEquals(
            listOf("यूट्यूब खोलो", "व्हाट्सऐप खोलो"),
            CommandSequenceParser.parse("यूट्यूब खोलो उसके बाद व्हाट्सऐप खोलो")
        )
    }

    @Test
    fun refusesAmbiguousOrOverlongSequences() {
        assertNull(CommandSequenceParser.parse("open YouTube"))
        assertNull(CommandSequenceParser.parse("open YouTube then"))
        assertNull(CommandSequenceParser.parse("one then two then three then four then five"))
    }

    @Test
    fun plannedStepsMustAllBeRecognizedByTheOfflineCommandEngine() {
        val engine = OfflineCommandEngine()
        val supported = CommandSequenceParser.parse("open YouTube then open WhatsApp")
        assertEquals(true, supported?.all { engine.process(it).action != CommandAction.None })

        val unsupported = CommandSequenceParser.parse("open YouTube then do something unknown")
        assertEquals(false, unsupported?.all { engine.process(it).action != CommandAction.None })
    }

    @Test
    fun doesNotSplitOrdinaryAndPhrases() {
        assertNull(CommandSequenceParser.parse("open YouTube and search for music"))
    }
}
