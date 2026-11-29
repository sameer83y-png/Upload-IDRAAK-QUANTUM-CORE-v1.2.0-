package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityMatchPolicyTest {
    @Test
    fun exactMatchWinsOverPartialMatches() {
        val labels = listOf(
            listOf("Settings and privacy"),
            listOf("Settings")
        )
        assertEquals(1, AccessibilityMatchPolicy.findUniqueMatchIndex(labels, "settings"))
    }

    @Test
    fun uniquePartialMatchIsAccepted() {
        val labels = listOf(
            listOf("Open camera"),
            listOf("Cancel")
        )
        assertEquals(0, AccessibilityMatchPolicy.findUniqueMatchIndex(labels, "camera"))
    }

    @Test
    fun ambiguousPartialMatchesAreRejected() {
        val labels = listOf(
            listOf("Open settings"),
            listOf("Settings and privacy")
        )
        assertNull(AccessibilityMatchPolicy.findUniqueMatchIndex(labels, "settings"))
    }

    @Test
    fun duplicateExactMatchesAreRejected() {
        val labels = listOf(listOf("Allow"), listOf("Allow"))
        assertNull(AccessibilityMatchPolicy.findUniqueMatchIndex(labels, "allow"))
    }

    @Test
    fun blankQueryIsRejected() {
        assertNull(AccessibilityMatchPolicy.findUniqueMatchIndex(listOf(listOf("Allow")), "  "))
    }

    @Test
    fun safeEditableTargetAllowsVisibleEnabledNonPasswordFields() {
        assertTrue(AccessibilityMatchPolicy.isSafeEditableTarget(true, true, true, false))
    }

    @Test
    fun safeEditableTargetRejectsPasswordFields() {
        assertFalse(AccessibilityMatchPolicy.isSafeEditableTarget(true, true, true, true))
    }

    @Test
    fun safeEditableTargetRejectsHiddenDisabledAndNonEditableFields() {
        assertFalse(AccessibilityMatchPolicy.isSafeEditableTarget(false, true, true, false))
        assertFalse(AccessibilityMatchPolicy.isSafeEditableTarget(true, false, true, false))
        assertFalse(AccessibilityMatchPolicy.isSafeEditableTarget(true, true, false, false))
    }

    @Test
    fun safeReadableNodeAllowsVisibleNonPasswordFields() {
        assertTrue(AccessibilityMatchPolicy.isSafeReadableNode(true, false))
    }

    @Test
    fun safeReadableNodeRejectsPasswordAndHiddenFields() {
        assertFalse(AccessibilityMatchPolicy.isSafeReadableNode(true, true))
        assertFalse(AccessibilityMatchPolicy.isSafeReadableNode(false, false))
    }
}
