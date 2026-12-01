package com.idraak.quantum.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherShortcutPolicyTest {
    @Test
    fun addsInstalledPackageWithoutChangingExistingEntries() {
        val existing = setOf("com.example.mail")
        val updated = LauncherShortcutPolicy.add(existing, "com.example.maps", "com.idraak.quantum")
        assertEquals(setOf("com.example.mail", "com.example.maps"), updated)
        assertEquals(setOf("com.example.mail"), existing)
    }

    @Test
    fun rejectsBlankOwnAndDuplicatePackages() {
        assertNull(LauncherShortcutPolicy.add(emptySet(), " ", "com.idraak.quantum"))
        assertNull(LauncherShortcutPolicy.add(emptySet(), "com.idraak.quantum", "com.idraak.quantum"))
        assertNull(
            LauncherShortcutPolicy.add(
                setOf("com.example.mail"), "com.example.mail", "com.idraak.quantum"
            )
        )
    }

    @Test
    fun enforcesMaximumPinnedShortcutCount() {
        val existing = (1..LauncherShortcutPolicy.MAX_PINNED_SHORTCUTS)
            .map { "com.example.app$it" }.toSet()
        assertNull(LauncherShortcutPolicy.add(existing, "com.example.extra", "com.idraak.quantum"))
        assertTrue(existing.size == LauncherShortcutPolicy.MAX_PINNED_SHORTCUTS)
    }

    @Test
    fun createsStableDistinctPreferenceKeys() {
        val first = LauncherShortcutPolicy.preferenceKey("com.example.mail")
        val second = LauncherShortcutPolicy.preferenceKey("com.example.maps")
        assertFalse(first == second)
        assertTrue(first.startsWith("launcher_app_"))
        assertEquals(first, LauncherShortcutPolicy.preferenceKey("com.example.mail"))
    }
}
