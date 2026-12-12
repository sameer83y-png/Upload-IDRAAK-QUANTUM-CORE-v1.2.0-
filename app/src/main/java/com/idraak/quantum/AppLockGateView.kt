package com.idraak.quantum

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.idraak.quantum.core.AppLockManager
import com.idraak.quantum.core.OwnerVoiceVerifier
import com.idraak.quantum.core.OwnerVoiceVerificationResult

/**
 * Shared unlock surface for private Idraak screens. Owner Voice is the normal
 * convenience path; Android device credentials are the recovery path.
 */
class AppLockGateView(
    private val activity: FragmentActivity,
    heading: String,
    private val onUnlocked: () -> Unit,
    private val onDeviceCredentialRequested: (Intent) -> Unit,
    private val onBack: (() -> Unit)? = null,
    private val requireDeviceAuthentication: Boolean = false
) : LinearLayout(activity) {
    private val status = TextView(activity)
    private val voiceButton = Button(activity)
    @Volatile private var abandoned = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(32), dp(28), dp(32))
        setBackgroundColor(
            activity.getSharedPreferences("idraak_settings", android.content.Context.MODE_PRIVATE)
                .getInt("background", Color.rgb(5, 10, 23))
        )

        addView(TextView(activity).apply {
            text = heading
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(
                activity.getSharedPreferences("idraak_settings", android.content.Context.MODE_PRIVATE)
                    .getInt("accent", Color.rgb(67, 218, 255))
            )
        }, match())

        addView(TextView(activity).apply {
            text = "Owner Voice سے تصدیق کریں، یا ضرورت پڑنے پر فون کا PIN، Pattern یا Password استعمال کریں۔"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, dp(14), 0, dp(18))
        }, match())

        status.apply {
            text = "واضح آواز میں دو سیکنڈ سے زیادہ بولیں۔"
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(10), 0, dp(8))
        }
        addView(status, match())

        if (requireDeviceAuthentication) {
            status.text = if (AppLockManager(activity).hasDeviceCredentialFallback()) {
                "اس محفوظ حصے کے لیے فون کا biometric یا PIN، Pattern، Password استعمال کریں۔"
            } else {
                "اس محفوظ حصے کو کھولنے سے پہلے Android Settings میں فون کا PIN، Pattern یا Password بنائیں۔"
            }
        } else {
            voiceButton.apply {
                text = "UNLOCK WITH OWNER VOICE"
                setOnClickListener { verifyOwnerVoice() }
            }
            addView(voiceButton, match())
        }

        if (BiometricManager.from(activity)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
        ) {
            addView(Button(activity).apply {
                text = "UNLOCK WITH DEVICE BIOMETRIC"
                setOnClickListener { authenticateBiometric() }
            }, match().apply { topMargin = dp(8) })
        }

        if (AppLockManager(activity).hasDeviceCredentialFallback()) {
            addView(Button(activity).apply {
                text = "UNLOCK WITH DEVICE PIN / PATTERN"
                setOnClickListener { requestDeviceCredential() }
            }, match().apply { topMargin = dp(8) })
        } else if (requireDeviceAuthentication) {
            addView(Button(activity).apply {
                text = "OPEN ANDROID SECURITY SETTINGS"
                setOnClickListener {
                    try {
                        activity.startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(
                            activity.applicationContext,
                            "app_lock.open_security_settings",
                            error
                        )
                        status.text = "Android Security Settings نہیں کھل سکیں۔ فون کی Settings میں Screen Lock فعال کریں۔"
                    }
                }
            }, match().apply { topMargin = dp(8) })
        }

        addView(Button(activity).apply {
            text = "BACK"
            setOnClickListener {
                abandoned = true
                onBack?.invoke() ?: activity.finish()
            }
        }, match().apply { topMargin = dp(16) })
    }

    private fun recoveryStatus(): String =
        if (AppLockManager(activity).hasDeviceCredentialFallback()) {
            "Device PIN، Pattern یا Password سے unlock کریں۔"
        } else {
            "Owner Voice دستیاب نہیں۔ Android Settings میں محفوظ فون PIN، Pattern یا Password بنائیں، پھر واپس آئیں۔"
        }

    private fun verifyOwnerVoice() {
        if (activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            status.text = "Microphone permission دستیاب نہیں۔ App Info میں اجازت فعال کریں۔ ${recoveryStatus()}"
            return
        }
        voiceButton.isEnabled = false
        status.text = "Owner کی آواز چیک ہو رہی ہے…"
        Thread({
            val verifier = OwnerVoiceVerifier(activity.applicationContext)
            val result = try {
                verifier.verifyDetailed(
                    OwnerVoiceVerifier.captureVerificationSample(activity.applicationContext)
                )
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    activity.applicationContext, "app_lock.private_screen_voice", error
                )
                OwnerVoiceVerificationResult.UNAVAILABLE
            } finally {
                verifier.release()
            }
            activity.runOnUiThread {
                if (abandoned || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                voiceButton.isEnabled = true
                if (!activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    status.text = "Idraak پس منظر میں چلا گیا تھا۔ واپس آ کر دوبارہ تصدیق کریں۔"
                    return@runOnUiThread
                }
                when (result) {
                    OwnerVoiceVerificationResult.MATCH -> onUnlocked()
                    OwnerVoiceVerificationResult.MISMATCH ->
                        status.text = "آواز Owner سے میچ نہیں ہوئی۔ Idraak لاک ہے۔"
                    OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO ->
                        status.text = "آواز واضح نہیں ملی۔ دوبارہ کوشش کریں۔"
                    OwnerVoiceVerificationResult.UNAVAILABLE ->
                        status.text = "Voice verification دستیاب نہیں۔ ${recoveryStatus()}"
                }
            }
        }, "idraak-private-screen-voice").start()
    }

    private fun authenticateBiometric() {
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (!abandoned && !activity.isFinishing && !activity.isDestroyed &&
                        activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                    ) {
                        onUnlocked()
                    } else {
                        status.text = "Unlock مکمل نہیں ہوا کیونکہ Idraak پس منظر میں چلا گیا تھا۔ دوبارہ تصدیق کریں۔"
                    }
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    status.text = errString.toString()
                }
                override fun onAuthenticationFailed() {
                    status.text = "Biometric match نہیں ہوا۔ دوبارہ کوشش کریں۔"
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Idraak")
            .setSubtitle("Use the biometric enrolled on this phone")
            .setNegativeButtonText("CANCEL")
            .build()
        try {
            prompt.authenticate(info)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                activity.applicationContext, "app_lock.biometric_prompt", error
            )
            status.text = "Biometric prompt نہیں کھل سکا۔ ${recoveryStatus()}"
        }
    }

    private fun requestDeviceCredential() {
        val keyguard = activity.getSystemService(android.content.Context.KEYGUARD_SERVICE) as? KeyguardManager
        val intent = keyguard?.createConfirmDeviceCredentialIntent(
            "Unlock Idraak",
            "Confirm your device PIN, pattern, or password"
        )
        if (intent == null) {
            status.text = "اس فون کا محفوظ Device Lock دستیاب نہیں۔"
            return
        }
        try {
            onDeviceCredentialRequested(intent)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                activity.applicationContext, "app_lock.device_credential_launch", error
            )
            status.text = "فون کا Device Lock تصدیق صفحہ نہیں کھل سکا۔"
        }
    }

    private fun match() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val REQUEST_DEVICE_CREDENTIAL = 7391
    }
}
