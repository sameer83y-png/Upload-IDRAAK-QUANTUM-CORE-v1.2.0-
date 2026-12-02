package com.idraak.quantum.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationAppAllowlistTest {
    @Test
    fun rejectsAppsNotExplicitlySelected() {
        assertFalse(
            NotificationAppAllowlist.shouldCapture(
                "com.example.chat", "com.idraak.quantum", emptySet()
            )
        )
    }

    @Test
    fun acceptsOnlySelectedThirdPartyApps() {
        val selected = setOf("com.example.chat")
        assertTrue(
            NotificationAppAllowlist.shouldCapture(
                "com.example.chat", "com.idraak.quantum", selected
            )
        )
        assertFalse(
            NotificationAppAllowlist.shouldCapture(
                "com.example.mail", "com.idraak.quantum", selected
            )
        )
    }

    @Test
    fun neverCapturesIdraakOwnNotifications() {
        assertFalse(
            NotificationAppAllowlist.shouldCapture(
                "com.idraak.quantum", "com.idraak.quantum",
                setOf("com.idraak.quantum")
            )
        )
    }
}
