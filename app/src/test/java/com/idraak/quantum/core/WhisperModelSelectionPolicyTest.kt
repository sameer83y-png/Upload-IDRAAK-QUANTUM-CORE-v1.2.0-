package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhisperModelSelectionPolicyTest {
    @Test
    fun prefersInt8WhenBothQuantizedFilesExist() {
        val selected = WhisperModelSelectionPolicy.select(
            setOf(
                "tiny-encoder.int8.onnx",
                "tiny-decoder.int8.onnx",
                "tiny-encoder.onnx",
                "tiny-decoder.onnx"
            )
        )

        assertEquals("tiny-encoder.int8.onnx" to "tiny-decoder.int8.onnx", selected)
    }

    @Test
    fun fallsBackToFullPrecisionWhenInt8PairIsIncomplete() {
        val selected = WhisperModelSelectionPolicy.select(
            setOf(
                "tiny-encoder.int8.onnx",
                "tiny-encoder.onnx",
                "tiny-decoder.onnx"
            )
        )

        assertEquals("tiny-encoder.onnx" to "tiny-decoder.onnx", selected)
    }

    @Test
    fun rejectsIncompletePairsInsteadOfMixingVariants() {
        val selected = WhisperModelSelectionPolicy.select(
            setOf("tiny-encoder.int8.onnx", "tiny-decoder.onnx")
        )

        assertNull(selected)
    }
}
