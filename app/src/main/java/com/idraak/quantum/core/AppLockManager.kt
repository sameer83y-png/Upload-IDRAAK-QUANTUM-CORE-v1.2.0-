package com.idraak.quantum.core

import android.app.KeyguardManager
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
     * Settings and private tools remain Owner-only once an Owner profile exists,
     * even when the optional main-screen App Lock is disabled.
     */
    fun requiresOwnerAuthentication(): Boolean =
        isEnabled() || OwnerVoiceProfileStore(appContext).hasStoredProfile()

    /**
     * Android's PIN, pattern, or password is the recovery path when voice
     * verification or biometrics are unavailable. Supported on this app's API 26+.
     */
    fun hasDeviceCredentialFallback(): Boolean {
        val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: return false
        if (!keyguard.isDeviceSecure) return false
        return keyguard.createConfirmDeviceCredentialIntent(
            "Unlock Idraak",
            "Confirm your device screen lock"
        ) != null
    }

    /**
     * Enable only after an Owner voice profile already exists on this device.
     * The profile itself remains encrypted by OwnerVoiceProfileStore.
     */
    fun enableOwnerVoiceLock(): Boolean {
        if (!OwnerVoiceProfileStore(appContext).hasProfile()) return false
        if (!hasDeviceCredentialFallback()) return false
        return preferences.edit()
            .putBoolean(KEY_OWNER_VOICE_LOCK_ENABLED, true)
            .commit()
    }

    fun disable() {
        preferences.edit()
            .putBoolean(KEY_OWNER_VOICE_LOCK_ENABLED, false)
            .commit()
    }

    companion object {
        private const val KEY_OWNER_VOICE_LOCK_ENABLED = "owner_voice_lock_enabled"
    }
}
