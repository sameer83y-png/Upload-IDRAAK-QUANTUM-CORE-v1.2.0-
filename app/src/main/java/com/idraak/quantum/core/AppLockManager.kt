package com.idraak.quantum.core

import android.content.Context

/**
 * Compatibility shim for older screen code.
 *
 * The separate Idraak app-password gate is intentionally disabled: the user
 * needs voice-first access and cannot reliably type on the damaged display.
 * Android's own lock screen and runtime permission prompts are unaffected.
 */
class AppLockManager(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("idraak_app_lock", Context.MODE_PRIVATE)

    init {
        // Remove any previously saved app-password verifier so it cannot
        // unexpectedly lock the user out after updating the app.
        preferences.edit().clear().apply()
    }

    fun isEnabled(): Boolean = false

    fun setPassword(password: CharArray): Boolean = false

    fun verify(password: CharArray): Boolean = false

    fun disable() {
        preferences.edit().clear().apply()
    }
}
