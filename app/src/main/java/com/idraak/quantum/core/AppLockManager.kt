package com.idraak.quantum.core

import android.content.Context

/**
 * Idraak's in-app access gate. This is separate from Android's device lock.
 * Owner voice enrollment is required before the gate can be enabled.
 */
class AppLockManager(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(
        "idraak_app_lock",
        Context.MODE_PRIVATE
    )

    fun isEnabled(): Boolean =
        preferences.getBoolean(KEY_OWNER_VOICE_LOCK_ENABLED, false)

    /**
     * Enable only after an Owner voice profile already exists on this device.
     * The profile itself remains encrypted by OwnerVoiceProfileStore.
     */
    fun enableOwnerVoiceLock(): Boolean {
        if (!OwnerVoiceProfileStore(appContext).hasProfile()) return false
        return preferences.edit()
            .putBoolean(KEY_OWNER_VOICE_LOCK_ENABLED, true)
            .commit()
    }

    fun disable() {
        preferences.edit()
            .putBoolean(KEY_OWNER_VOICE_LOCK_ENABLED, false)
            .commit()
    }

    // Retained for compatibility with older screen code. Password unlock is
    // intentionally not advertised or enabled by this voice-first lock.
    fun setPassword(password: CharArray): Boolean = false
    fun verify(password: CharArray): Boolean = false

    companion object {
        private const val KEY_OWNER_VOICE_LOCK_ENABLED = "owner_voice_lock_enabled"
    }
}
