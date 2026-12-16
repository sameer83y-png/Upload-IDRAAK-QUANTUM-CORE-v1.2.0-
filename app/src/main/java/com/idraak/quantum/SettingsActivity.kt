package com.idraak.quantum

import android.Manifest
import android.app.KeyguardManager
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.text.InputType
import com.idraak.quantum.core.GeminiKeyStore
import com.idraak.quantum.core.GeminiBrainClient
import com.idraak.quantum.core.IdraakAutoUpdater
import com.idraak.quantum.core.DownloadedIdraakUpdate
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import com.idraak.quantum.core.IdraakAccessibilityService
import com.idraak.quantum.core.ReminderPermissionRecovery
import com.idraak.quantum.core.NotificationEventStore
import com.idraak.quantum.core.NotificationAppAllowlist
import com.idraak.quantum.core.OwnerVoiceVerifier
import com.idraak.quantum.core.IdraakWakeWordService
import com.idraak.quantum.core.FamilyVoicePermissions
import com.idraak.quantum.core.ScreenCaptureService
import com.idraak.quantum.core.ScreenFrameStore

class SettingsActivity : androidx.fragment.app.FragmentActivity() {
    companion object { private const val REQUEST_DEVICE_CREDENTIAL = 6101 }
    private val preferences by lazy { getSharedPreferences("idraak_settings", MODE_PRIVATE) }
    private lateinit var permissionStatus: TextView
    private lateinit var geminiKeyInput: EditText
    private lateinit var geminiModelInput: EditText
    private var voiceDiscoveryEngine: TextToSpeech? = null
    private var backgroundVoiceStatus: TextView? = null
    private var controllerSetupStatus: TextView? = null
    private var notificationAccessStatusView: TextView? = null
    private var screenCaptureStatusView: TextView? = null

    private var settingsAuthorized = false
    private var reauthenticationRequired = false
    private var settingsLockStatusView: TextView? = null
    private var pendingFamilyManagerUnlock = false
    private var deviceCredentialInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsAuthorized = !com.idraak.quantum.core.AppLockManager(this).requiresOwnerAuthentication()
        if (settingsAuthorized) render() else showSettingsUnlockScreen()
    }

    override fun onResume() {
        super.onResume()
        if (reauthenticationRequired &&
            com.idraak.quantum.core.AppLockManager(this).requiresOwnerAuthentication()
        ) {
            reauthenticationRequired = false
            settingsAuthorized = false
            showSettingsUnlockScreen()
        }
        if (settingsAuthorized) {
            // Do not leave the microphone running if the user disabled its visible notification.
            if (preferences.getBoolean("voice_background_enabled", false) &&
                !IdraakWakeWordService.canShowForegroundNotification(this)
            ) {
                preferences.edit().putBoolean("voice_background_enabled", false).commit()
                stopService(Intent(this, IdraakWakeWordService::class.java))
                backgroundVoiceStatus?.text =
                    "Background listening stopped because its ongoing notification is disabled. Enable Idraak notifications before starting it again."
                IdraakDiagnostics.recordEvent(
                    applicationContext,
                    "background_voice_stopped_notification_no_longer_visible"
                )
            }
            if (ScreenFrameStore.isCapturing && !ScreenCaptureService.canShowForegroundNotification(this)) {
                stopService(Intent(this, ScreenCaptureService::class.java))
                IdraakDiagnostics.recordEvent(applicationContext, "screen_capture_stopped_notification_disabled")
            }
            // Returning from Android App Settings may grant notifications without a permission callback.
            ReminderPermissionRecovery.restorePendingIfAllowed(this)
            if (::permissionStatus.isInitialized) updatePermissionStatus()
            notificationAccessStatusView?.text = if (isNotificationAccessEnabled()) {
                "Notification access: ENABLED"
            } else {
                "Notification access: NOT ENABLED — open Android Notification Access settings to reconnect."
            }
            refreshControllerSetupStatus()
            screenCaptureStatusView?.text = screenCaptureStatusText()
            resumePendingControllerSetup()
        }
    }

    override fun onStop() {
        if (settingsAuthorized &&
            !deviceCredentialInProgress &&
            !isFinishing &&
            com.idraak.quantum.core.AppLockManager(this).requiresOwnerAuthentication()
        ) {
            reauthenticationRequired = true
            settingsAuthorized = false
            // Do not keep a background microphone owner alive while the locked
            // Settings surface is away or an Owner verification screen is shown.
            stopService(Intent(this, IdraakWakeWordService::class.java))
        }
        super.onStop()
    }

    private fun showSettingsUnlockScreen() {
        settingsAuthorized = false
        val lockManager = com.idraak.quantum.core.AppLockManager(this)
        if (!lockManager.requiresOwnerAuthentication()) {
            settingsAuthorized = true
            render()
            return
        }
        // Owner Voice must have exclusive microphone access on the lock screen.
        stopService(Intent(this, IdraakWakeWordService::class.java))
        val background = preferences.getInt("background", Color.rgb(5, 10, 23))
        val accent = preferences.getInt("accent", Color.rgb(67, 218, 255))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            setBackgroundColor(background)
        }
        root.addView(TextView(this).apply {
            text = "IDRAAK PRIVATE SETTINGS"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(accent)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Private settings میں Owner کی voice similarity اکیلی کافی نہیں۔ فون کا biometric یا PIN، Pattern، Password استعمال کریں۔"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(0), dp(16), dp(0), dp(18))
        }, matchWrap())
        val status = TextView(this).apply {
            text = if (lockManager.hasDeviceCredentialFallback()) {
                "فون کی محفوظ شناخت سے تصدیق کریں۔"
            } else {
                "پہلے Android Settings میں PIN، Pattern یا Password بنائیں۔"
            }
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(10), dp(0), dp(4))
        }
        root.addView(status, matchWrap())
        settingsLockStatusView = status
        if (BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS) {
            root.addView(Button(this).apply {
                text = "UNLOCK WITH DEVICE BIOMETRIC"
                setOnClickListener {
                    val availability = BiometricManager.from(this@SettingsActivity)
                        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    if (availability != BiometricManager.BIOMETRIC_SUCCESS) {
                        status.text = "اس فون میں biometric دستیاب نہیں۔"
                    } else {
                        val prompt = BiometricPrompt(
                            this@SettingsActivity,
                            mainExecutor,
                            object : BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                    if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                                        status.text = "Unlock مکمل نہیں ہوا کیونکہ Settings پس منظر میں چلی گئی تھیں۔ دوبارہ تصدیق کریں۔"
                                        return
                                    }
                                    reauthenticationRequired = false
                                    settingsAuthorized = true
                                    render()
                                }
                                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                    status.text = errString.toString()
                                }
                                override fun onAuthenticationFailed() {
                                    status.text = "Biometric match نہیں ہوا۔ دوبارہ کوشش کریں۔"
                                }
                            }
                        )
                        val promptInfo = BiometricPrompt.PromptInfo.Builder()
                            .setTitle("Unlock Idraak Settings")
                            .setSubtitle("Use the biometric enrolled on this phone")
                            .setNegativeButtonText("CANCEL")
                            .build()
                        try {
                            prompt.authenticate(promptInfo)
                        } catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(
                                applicationContext, "settings_lock.biometric_prompt", error
                            )
                            status.text = if (lockManager.hasDeviceCredentialFallback()) {
                                "Biometric prompt نہیں کھل سکا۔ Device PIN، Pattern یا Password استعمال کریں۔"
                            } else {
                                "Biometric prompt نہیں کھل سکا۔ Android Settings میں محفوظ فون PIN، Pattern یا Password بنائیں۔"
                            }
                        }
                    }
                }
            }, matchWrap().apply { topMargin = dp(8) })
        }
        if (lockManager.hasDeviceCredentialFallback()) {
            root.addView(Button(this).apply {
                text = "UNLOCK WITH DEVICE PIN / PATTERN"
                setOnClickListener { requestSettingsDeviceCredential(status) }
            }, matchWrap().apply { topMargin = dp(8) })
        }
        root.addView(Button(this).apply {
            text = "BACK TO IDRAAK"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = dp(16) })
        setContentView(root)
    }

    private fun requestSettingsDeviceCredential(status: TextView) {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        val credentialIntent = keyguard?.createConfirmDeviceCredentialIntent(
            "Unlock Idraak Settings",
            "Confirm your device PIN, pattern, or password"
        )
        if (credentialIntent == null) {
            status.text = "اس فون کا محفوظ PIN، Pattern یا Password دستیاب نہیں۔"
            return
        }
        try {
            deviceCredentialInProgress = true
            startActivityForResult(credentialIntent, REQUEST_DEVICE_CREDENTIAL)
        } catch (error: Exception) {
            deviceCredentialInProgress = false
            IdraakDiagnostics.recordNonFatal(applicationContext, "settings_lock.device_credential", error)
            status.text = "فون کا Device Lock تصدیق صفحہ نہیں کھل سکا۔"
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_DEVICE_CREDENTIAL) return
        deviceCredentialInProgress = false
        reauthenticationRequired = false
        if (resultCode == Activity.RESULT_OK) {
            settingsLockStatusView = null
            settingsAuthorized = true
            val openFamilyManager = pendingFamilyManagerUnlock
            pendingFamilyManagerUnlock = false
            render()
            if (openFamilyManager) showFamilyVoiceManagerDialog()
        } else if (pendingFamilyManagerUnlock) {
            pendingFamilyManagerUnlock = false
            if (com.idraak.quantum.core.AppLockManager(this).requiresOwnerAuthentication()) {
                settingsAuthorized = false
                showSettingsUnlockScreen()
            } else {
                settingsAuthorized = true
                render()
            }
        } else {
            settingsLockStatusView?.text = "Device Lock تصدیق مکمل نہیں ہوئی۔ Settings لاک ہیں۔"
        }
    }


    private fun showFamilyVoiceManager() {
        pendingFamilyManagerUnlock = true
        // Owner Voice verification needs exclusive microphone access. Pause the
        // opt-in wake-word service; MainActivity re-arms it when Settings closes.
        stopService(Intent(this, IdraakWakeWordService::class.java))
        setContentView(
            AppLockGateView(
                this,
                "VERIFY OWNER TO MANAGE FAMILY",
                onUnlocked = {
                    pendingFamilyManagerUnlock = false
                    settingsAuthorized = true
                    reauthenticationRequired = false
                    render()
                    showFamilyVoiceManagerDialog()
                },
                onDeviceCredentialRequested = { intent ->
                    pendingFamilyManagerUnlock = true
                    deviceCredentialInProgress = true
                    try {
                        startActivityForResult(intent, REQUEST_DEVICE_CREDENTIAL)
                    } catch (error: Exception) {
                        deviceCredentialInProgress = false
                        pendingFamilyManagerUnlock = false
                        throw error
                    }
                },
                onBack = {
                    pendingFamilyManagerUnlock = false
                    render()
                }
            )
        )
    }

    private fun showFamilyVoiceManagerDialog() {
        if (!settingsAuthorized) return
        val verifier = OwnerVoiceVerifier(applicationContext)
        val members = try {
            verifier.familyMembers()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "settings.family_voice_list", error)
            android.widget.Toast.makeText(this, "Family voice profiles نہیں کھل سکے۔", android.widget.Toast.LENGTH_LONG).show()
            return
        } finally {
            verifier.release()
        }
        if (members.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Family Voice Profiles")
                .setMessage("ابھی کوئی Family Member محفوظ نہیں ہے۔")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val labels = members.map { "${it.displayName} — ${it.relationship}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Family Voice Profiles")
            .setItems(labels) { _, index ->
                val selected = members[index]
                val current = selected.permissions
                val permissionLabels = arrayOf("Apps کھولنا", "Calls کرنا", "Alarms اور reminders", "Volume control", "عام گفتگو / سوالات")
                val checked = booleanArrayOf(current.openApps, current.calls, current.alarmsAndReminders, current.volumeControl, current.conversations)
                AlertDialog.Builder(this)
                    .setTitle("${selected.displayName} — Permissions")
                    .setMultiChoiceItems(permissionLabels, checked) { _, which, enabled -> checked[which] = enabled }
                    .setPositiveButton("SAVE") { _, _ ->
                        val permissions = FamilyVoicePermissions(checked[0], checked[1], checked[2], checked[3], checked[4])
                        val manager = OwnerVoiceVerifier(applicationContext)
                        val saved = try { manager.updateFamilyMemberPermissions(selected.id, permissions) }
                        catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(applicationContext, "settings.family_voice_permissions", error)
                            false
                        } finally { manager.release() }
                        android.widget.Toast.makeText(this, if (saved) "Permissions محفوظ ہو گئیں۔" else "Permissions محفوظ نہیں ہو سکیں۔", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    .setNeutralButton("REMOVE") { _, _ ->
                        AlertDialog.Builder(this)
                            .setTitle("Remove ${selected.displayName}?")
                            .setMessage("اس Family Member کی encrypted voice profile فون سے حذف ہو جائے گی۔")
                            .setNegativeButton("CANCEL", null)
                            .setPositiveButton("REMOVE") { _, _ ->
                                val manager = OwnerVoiceVerifier(applicationContext)
                                val removed = try { manager.removeFamilyMember(selected.id) }
                                catch (error: Exception) {
                                    IdraakDiagnostics.recordNonFatal(applicationContext, "settings.family_voice_remove", error)
                                    false
                                } finally { manager.release() }
                                android.widget.Toast.makeText(this, if (removed) "Family voice profile ہٹا دی گئی۔" else "Profile نہیں ہٹ سکی۔", android.widget.Toast.LENGTH_SHORT).show()
                            }.show()
                    }
                    .setNegativeButton("CANCEL", null)
                    .show()
            }
            .setNegativeButton("CLOSE", null)
            .show()
    }

    private fun render() {
        // Theme changes and unlock flows rebuild this screen. Release the prior
        // voice-discovery engine first so repeated renders do not leak TTS services.
        releaseVoiceDiscoveryEngine()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
            setBackgroundColor(preferences.getInt("background", Color.rgb(5, 10, 23)))
        }
        root.addView(TextView(this).apply {
            text = "IDRAAK CONTROL CENTER"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(0), dp(0), dp(10))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "PERSONALIZATION  •  DEVICE ACCESS  •  PRIVACY"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(dp(0), dp(0), dp(0), dp(26))
        }, matchWrap())

        addFullControllerSetupSection(root)

        root.addView(TextView(this).apply {
            text = "CHOOSE YOUR CORE THEME"
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(dp(0), dp(8), dp(0), dp(4))
        }, matchWrap())
        addThemeButton(root, "QUANTUM CYAN", Color.rgb(67, 218, 255), Color.rgb(5, 10, 23))
        addThemeButton(root, "NEBULA VIOLET", Color.rgb(183, 132, 255), Color.rgb(12, 8, 27))
        addThemeButton(root, "EMERALD CORE", Color.rgb(91, 235, 170), Color.rgb(4, 18, 17))
        addThemeButton(root, "SOLAR GOLD", Color.rgb(255, 202, 92), Color.rgb(24, 17, 5))
        addThemeButton(root, "CRIMSON PULSE", Color.rgb(255, 105, 125), Color.rgb(25, 6, 13))
        addThemeButton(root, "ARCTIC BLUE", Color.rgb(145, 205, 255), Color.rgb(5, 15, 29))
        addThemeButton(root, "ROSE QUARTZ", Color.rgb(255, 164, 205), Color.rgb(27, 10, 20))
        addThemeButton(root, "OBSIDIAN LIME", Color.rgb(190, 240, 92), Color.rgb(10, 15, 5))
        addAvatarAnimationSection(root)
        addBackgroundVoiceControlSection(root)
        addVoiceControlSection(root)
        addScreenUnderstandingSection(root)
        root.addView(Button(this).apply {
            text = "MANAGE FAMILY VOICES"
            setOnClickListener { showFamilyVoiceManager() }
        }, matchWrap().apply { topMargin = dp(10) })
        root.addView(Button(this).apply {
            text = "ADD FAMILY VOICE MEMBER"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, FamilyVoiceEnrollmentActivity::class.java))
            }
        }, matchWrap().apply { topMargin = dp(10) })
        root.addView(Button(this).apply {
            text = "ENROLL / UPDATE OWNER VOICE"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, OwnerVoiceEnrollmentActivity::class.java))
            }
        }, matchWrap().apply { topMargin = dp(10) })
        root.addView(TextView(this).apply {
            text = "Background voice commands require an enrolled owner voice. Unknown or unclear speakers are ignored. Continuous wake-word listening keeps the CPU active while enabled and uses extra battery; stop it from the ongoing notification. Voice matching is probabilistic and is not a secure replacement for the phone lock."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(6), dp(4), dp(10))
        }, matchWrap())
        addNotificationControlSection(root)

        root.addView(Button(this).apply {
            text = "SET UP OFFLINE URDU NEURAL VOICE"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, OfflineUrduNeuralVoiceActivity::class.java))
            }
        }, matchWrap().apply { topMargin = dp(10) })

        root.addView(Button(this).apply {
            text = "OPEN CRASH & ERROR REPORTS"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, DiagnosticsActivity::class.java))
            }
        }, matchWrap().apply { topMargin = dp(10) })

        root.addView(Button(this).apply {
            text = "CHECK & INSTALL IDRAAK UPDATES"
            setOnClickListener {
                android.widget.Toast.makeText(
                    this@SettingsActivity,
                    "Checking official release and verifying APK…",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                val updater = IdraakAutoUpdater(this@SettingsActivity)
                Thread {
                    val outcome: Any? = try {
                        updater.checkAndDownload(BuildConfig.VERSION_NAME)
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(
                            applicationContext,
                            "updates.manual_check",
                            error
                        )
                        error
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when (outcome) {
                            null -> android.widget.Toast.makeText(
                                this@SettingsActivity,
                                "Idraak is up to date.",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            is Exception -> android.app.AlertDialog.Builder(this@SettingsActivity)
                                .setTitle("IDRAAK UPDATE")
                                .setMessage(outcome.message ?: "Update verification failed. No changes were made.")
                                .setPositiveButton("OK", null)
                                .show()
                            is DownloadedIdraakUpdate -> android.app.AlertDialog.Builder(this@SettingsActivity)
                                .setTitle("Verified update: " + outcome.version)
                                .setMessage("The official APK was downloaded. Its SHA-256, package name and signing identity passed verification. Android will show its own installation screen.")
                                .setNegativeButton("LATER", null)
                                .setPositiveButton("INSTALL") { _, _ ->
                                    try {
                                        val opened = updater.install(outcome)
                                        if (!opened) {
                                            android.widget.Toast.makeText(
                                                this@SettingsActivity,
                                                "Allow Idraak to install apps on the next Android screen, then check for updates again.",
                                                android.widget.Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    } catch (error: Exception) {
                                        IdraakDiagnostics.recordNonFatal(
                                            applicationContext,
                                            "updates.manual_install_prompt",
                                            error
                                        )
                                        android.widget.Toast.makeText(
                                            this@SettingsActivity,
                                            error.message ?: "Could not open Android installer.",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                                .show()
                            else -> android.widget.Toast.makeText(
                                this@SettingsActivity,
                                "Update result was not recognized. Nothing was installed.",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }.start()
            }
        }, matchWrap().apply { topMargin = dp(16) })


        root.addView(TextView(this).apply {
            text = "HYBRID APP PLUGIN MANAGER"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(28), dp(0), dp(8))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Discover installed apps, connect only after your approval, and disconnect whenever you want. Unsupported apps continue to use Android intents and Accessibility where available."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "OPEN APP PLUGIN MANAGER"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, PluginManagerActivity::class.java))
            }
        }, matchWrap())

        addAppLockNotice(root)
        addReleaseSigningSection(root)

        root.addView(TextView(this).apply {
            text = "GEMINI BRAIN (OPTIONAL)"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(26), dp(0), dp(8))
        }, matchWrap())
        geminiKeyInput = EditText(this).apply {
            hint = "Paste your own Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(geminiKeyInput, matchWrap())
        root.addView(Button(this).apply {
            text = "GET GEMINI API KEY — OPEN GOOGLE AI STUDIO"
            setOnClickListener {
                openSettingsTarget(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/app/apikey")),
                    "settings.open_google_ai_studio",
                    "A browser could not be opened. Open Google AI Studio manually."
                )
            }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(TextView(this).apply {
            text = "How to get your key: 1) Open Google AI Studio. 2) Sign in to your Google account. 3) Open API keys and choose Create API key. 4) Copy the key and paste it above, then tap SAVE GEMINI SETTINGS. Keep the key private. Check Google AI Studio usage and billing before using paid services."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(6), dp(4), dp(12))
        }, matchWrap())
        geminiModelInput = EditText(this).apply {
            hint = "Gemini model (default: " + GeminiBrainClient.DEFAULT_MODEL + ")"
            setText(preferences.getString("gemini_model", GeminiBrainClient.DEFAULT_MODEL))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(geminiModelInput, matchWrap().apply { topMargin = dp(8) })
        root.addView(Button(this).apply {
            text = "SAVE GEMINI SETTINGS"
            setOnClickListener {
                val model = geminiModelInput.text.toString().trim().ifBlank { GeminiBrainClient.DEFAULT_MODEL }
                if (!model.matches(Regex("[A-Za-z0-9._-]{1,80}"))) {
                    geminiModelInput.error = "Use a valid Gemini model name."
                    return@setOnClickListener
                }
                try {
                    val enteredKey = geminiKeyInput.text.toString()
                    // The key field is intentionally blank on screen; blank means keep the
                    // existing encrypted key. Use the explicit Remove button to delete it.
                    if (enteredKey.isNotBlank()) {
                        GeminiKeyStore(this@SettingsActivity).save(enteredKey)
                    }
                    try {
                        preferences.edit().putString("gemini_model", model).apply()
                    } catch (storageError: Exception) {
                        IdraakDiagnostics.recordNonFatal(
                            applicationContext,
                            "settings.gemini_model_save",
                            storageError
                        )
                        throw storageError
                    }
                    android.widget.Toast.makeText(
                        this@SettingsActivity,
                        "Gemini settings saved securely on this device.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    geminiKeyInput.text.clear()
                    geminiModelInput.error = null
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "settings.gemini_save",
                        error
                    )
                    android.widget.Toast.makeText(
                        this@SettingsActivity,
                        error.message ?: "Could not save Gemini settings securely.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(Button(this).apply {
            text = "REMOVE SAVED GEMINI KEY"
            setOnClickListener {
                GeminiKeyStore(this@SettingsActivity).clear()
                geminiKeyInput.text.clear()
                android.widget.Toast.makeText(this@SettingsActivity, "Gemini key removed.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, matchWrap().apply { topMargin = dp(6) })
        root.addView(TextView(this).apply {
            text = "Gemini settings are saved for future integration. In the current offline-first build, Gemini is not called: unknown commands remain on this device and ask for clarification. Phone actions are handled only by Idraak's offline engine."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(8), dp(4), dp(14))
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "IDRAAK PERMISSION MANAGER"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(30), dp(0), dp(8))
        }, matchWrap())

        permissionStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(permissionStatus, matchWrap())
        updatePermissionStatus()

        root.addView(Button(this).apply {
            text = "REQUEST REQUIRED APP PERMISSIONS"
            setOnClickListener { requestRuntimePermissions() }
        }, matchWrap().apply { topMargin = dp(10) })
        root.addView(Button(this).apply {
            text = "ENABLE CONTACT ACCESS FOR CALLS"
            setOnClickListener { requestContactPermission() }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(Button(this).apply {
            text = "ENABLE ACCESSIBILITY CONTROL"
            setOnClickListener {
                openSettingsTarget(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    "settings.open_accessibility",
                    "Android Accessibility settings could not be opened. Open them manually."
                )
            }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(Button(this).apply {
            text = "OPEN IDRAAK SYSTEM PERMISSIONS"
            setOnClickListener {
                openSettingsTarget(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    },
                    "settings.open_app_permissions",
                    "Android app-permission settings could not be opened. Open them manually."
                )
            }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(Button(this).apply {
            text = "CHECK PERMISSION STATUS"
            setOnClickListener { showPermissionStatusDialog() }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(TextView(this).apply {
            text = "Android keeps control of sensitive permissions. Idraak only requests permissions needed for its features; Accessibility must be enabled by you in Android Settings."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "BACK TO IDRAAK"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = dp(12) })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
    }

    private fun addAppLockNotice(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "APP ACCESS"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(28), dp(0), dp(8))
        }, matchWrap())
        val manager = com.idraak.quantum.core.AppLockManager(this)
        val status = TextView(this).apply {
            text = if (manager.isEnabled()) {
                "Idraak App Lock is enabled. Owner Voice, device biometric, or Android device PIN, pattern, or password can unlock Idraak."
            } else {
                "Idraak App Lock is off. Enroll Owner Voice and enable Android PIN, pattern, or password so a reliable recovery path is available."
            }
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(dp(12), dp(10), dp(12), dp(12))
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(status, matchWrap())
        root.addView(Button(this).apply {
            text = if (manager.isEnabled()) "DISABLE IDRAAK APP LOCK" else "ENABLE OWNER VOICE APP LOCK"
            setOnClickListener {
                if (manager.isEnabled()) {
                    manager.disable()
                    status.text = "Idraak App Lock is disabled. Android device security is unchanged."
                    text = "ENABLE OWNER VOICE APP LOCK"
                } else if (manager.enableOwnerVoiceLock()) {
                    status.text = "Idraak App Lock enabled. Owner Voice, device biometric, or Android device PIN, pattern, or password can unlock Idraak."
                    text = "DISABLE IDRAAK APP LOCK"
                } else if (!manager.hasDeviceCredentialFallback()) {
                    status.text = "पहले Android फोन में सुरक्षित PIN, Pattern या Password lock चालू करें। इसके बिना App Lock की सुरक्षित recovery उपलब्ध नहीं होगी।"
                } else {
                    status.text = "पहले Settings में Owner Voice Profile enroll करें। बिना Owner profile के App Lock चालू नहीं होगा।"
                }
            }
        }, matchWrap().apply { topMargin = dp(10) })
        root.addView(TextView(this).apply {
            text = "This lock protects Idraak only; it does not unlock or replace Android's device lock. Voice matching can be spoofed and is not strong authentication. Keep Android PIN/biometric protection enabled. If background voice is enabled, it pauses while the app is locked and resumes after Owner unlocks. Sensitive device actions still require Android-approved confirmation."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(8), dp(4), dp(10))
        }, matchWrap())
    }

    private fun addReleaseSigningSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "RELEASE SIGNING & SELF-UPDATES"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(28), dp(0), dp(8))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "This is a developer publishing credential, not an app password. Idraak never receives or reads it. Create and keep your signing keystore privately, then add these four values as GitHub Actions Secrets: IDRAAK_KEYSTORE_BASE64, IDRAAK_KEYSTORE_PASSWORD, IDRAAK_KEY_ALIAS, IDRAAK_KEY_PASSWORD. Do not paste them into Idraak, chat, source code, or a public file. GitHub uses them only to sign official release APKs."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(8), dp(4), dp(10))
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "OPEN GITHUB RELEASE SECRETS"
            setOnClickListener {
                openSettingsTarget(
                    Intent(Intent.ACTION_VIEW, Uri.parse(
                        "https://github.com/sameer83y-png/Upload-IDRAAK-QUANTUM-CORE-v1.2.0-/settings/secrets/actions"
                    )),
                    "settings.open_github_secrets",
                    "GitHub could not be opened. Open the repository Settings manually."
                )
            }
        }, matchWrap())
    }


    /**
     * Continuous wake-word listening is deliberately opt-in. The user must press Start,
     * grant microphone access, and (where Android requires it) allow notifications before
     * the foreground microphone service is started.
     */
    /**
     * One-time setup for hands-free control. Android still requires the user to
     * approve runtime permissions and manually enable Accessibility in system settings.
     * Once the user returns with Accessibility enabled, the foreground voice service
     * starts automatically; no extra in-app Start tap is needed.
     */
    private fun addFullControllerSetupSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "FULL VOICE CONTROLLER SETUP"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(18), dp(0), dp(8))
        }, matchWrap())

        controllerSetupStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(Color.rgb(18, 28, 45))
        }
        root.addView(controllerSetupStatus, matchWrap())

        root.addView(Button(this).apply {
            text = "SET UP HANDS-FREE VOICE CONTROL"
            setOnClickListener { beginFullControllerSetup() }
        }, matchWrap().apply { topMargin = dp(8) })

        root.addView(Button(this).apply {
            text = "SET IDRAAK AS DEFAULT HOME SCREEN"
            setOnClickListener { requestDefaultHomeLauncher() }
        }, matchWrap().apply { topMargin = dp(6) })

        root.addView(TextView(this).apply {
            text = "Setup requires microphone permission and your manual approval of Idraak Accessibility in Android Settings. After you enable it and return here, Idraak starts listening automatically. Choose Idraak as the default Home app separately if you want it to replace your current launcher. Notification Access is optional and only needed for reading selected app notifications."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(8), dp(4), dp(12))
        }, matchWrap())

        refreshControllerSetupStatus()
    }

    private fun beginFullControllerSetup() {
        val requested = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requested.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requested.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        preferences.edit().putBoolean("controller_setup_pending", true).apply()
        if (requested.isNotEmpty()) {
            requestPermissions(requested.toTypedArray(), REQUEST_FULL_CONTROLLER_SETUP)
        } else {
            openAccessibilityForControllerSetup()
        }
    }

    private fun openAccessibilityForControllerSetup() {
        if (isAccessibilityEnabled()) {
            resumePendingControllerSetup()
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            controllerSetupStatus?.text =
                "Android Accessibility settings کھل گئی ہیں۔ وہاں Idraak Accessibility فعال کریں، پھر واپس آئیں؛ voice service خود شروع ہو جائے گی۔"
        } catch (error: Exception) {
            preferences.edit().putBoolean("controller_setup_pending", false).apply()
            IdraakDiagnostics.recordNonFatal(
                applicationContext, "settings.full_controller_accessibility", error
            )
            controllerSetupStatus?.text =
                "Accessibility settings نہیں کھل سکیں۔ Android Settings میں Accessibility کھول کر Idraak فعال کریں۔"
        }
    }

    private fun resumePendingControllerSetup() {
        if (!preferences.getBoolean("controller_setup_pending", false)) return
        val microphoneGranted =
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        if (!microphoneGranted || !notificationsGranted) {
            controllerSetupStatus?.text =
                "Setup رکا ہوا ہے: microphone اور notification کی مطلوبہ اجازتیں دیں، پھر دوبارہ setup چلائیں۔"
            return
        }
        if (!isAccessibilityEnabled()) {
            controllerSetupStatus?.text =
                "ایک Android قدم باقی ہے: Idraak Accessibility فعال کریں۔ واپس آتے ہی voice service خود شروع ہو جائے گی۔"
            return
        }

        preferences.edit()
            .putBoolean("controller_setup_pending", false)
            .apply()
        // Reuse the normal start path so Owner enrollment and all runtime checks
        // are enforced consistently for both manual and guided setup.
        startBackgroundVoiceFromSettings()
        refreshControllerSetupStatus()
    }

    private fun refreshControllerSetupStatus() {
        val view = controllerSetupStatus ?: return
        val microphone = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val accessibility = isAccessibilityEnabled()
        val enabled = preferences.getBoolean("voice_background_enabled", false)
        val notificationPermission = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        view.text = buildString {
            append("Microphone: ").append(if (microphone) "READY" else "NEEDS PERMISSION")
            append("\nAccessibility control: ").append(if (accessibility) "ENABLED" else "NEEDS YOUR APPROVAL")
            append("\nNotification permission: ").append(if (notificationPermission) "READY" else "NEEDS PERMISSION")
            append("\nBackground voice: ").append(if (enabled) "ENABLED" else "OFF")
            append("\nDefault Home app: ").append(if (isDefaultHomeLauncher()) "IDRAAK" else "NOT SET")
        }
    }

    private fun isDefaultHomeLauncher(): Boolean {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == packageName
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext, "settings.default_home_status", error
            )
            false
        }
    }

    private fun requestDefaultHomeLauncher() {
        if (isDefaultHomeLauncher()) {
            controllerSetupStatus?.text = "Idraak is already the default Home app."
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roleManager = getSystemService(android.app.role.RoleManager::class.java)
                if (roleManager != null &&
                    roleManager.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)
                ) {
                    startActivity(
                        roleManager.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME)
                    )
                    return
                }
            }
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext, "settings.default_home_request", error
            )
            controllerSetupStatus?.text =
                "Android Home settings نہیں کھل سکیں۔ فون کی Settings میں Default apps > Home app کھول کر Idraak منتخب کریں۔"
        }
    }

    private fun screenCaptureStatusText(): String =
        if (ScreenFrameStore.isCapturing) {
            "LIVE SCREEN CAPTURE: ACTIVE — frames remain on this device in memory only."
        } else {
            "LIVE SCREEN CAPTURE: OFF — Accessibility remains available independently."
        }

    private fun addScreenUnderstandingSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "LIVE SCREEN UNDERSTANDING"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(24), dp(0), dp(8))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Android will ask before every capture session. While active, Idraak shows a persistent notification with a STOP action. Captured frames stay in memory on this phone; they are not saved as screenshots or uploaded."
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }, matchWrap())
        screenCaptureStatusView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(Color.rgb(22, 34, 54))
            text = screenCaptureStatusText()
        }
        root.addView(screenCaptureStatusView, matchWrap())
        root.addView(Button(this).apply {
            text = "START LIVE SCREEN UNDERSTANDING"
            setOnClickListener {
                if (ScreenFrameStore.isCapturing) {
                    screenCaptureStatusView?.text = screenCaptureStatusText()
                    return@setOnClickListener
                }
                try {
                    startActivity(Intent(this@SettingsActivity, ScreenCaptureConsentActivity::class.java))
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(applicationContext, "settings.screen_capture_consent", error)
                    screenCaptureStatusView?.text = "Android screen-capture permission could not be opened."
                }
            }
        }, matchWrap().apply { topMargin = dp(8) })
        root.addView(Button(this).apply {
            text = "STOP LIVE SCREEN UNDERSTANDING"
            setOnClickListener {
                stopService(Intent(this@SettingsActivity, ScreenCaptureService::class.java))
                screenCaptureStatusView?.text = "LIVE SCREEN CAPTURE: STOPPING / OFF"
            }
        }, matchWrap().apply { topMargin = dp(6) })
    }

    private fun addBackgroundVoiceControlSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "BACKGROUND WAKE-WORD LISTENING"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(4), dp(14), dp(4), dp(4))
        }, matchWrap())
        backgroundVoiceStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        root.addView(backgroundVoiceStatus, matchWrap())
        fun refreshStatus() {
            val enabled = preferences.getBoolean("voice_background_enabled", false)
            val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val notificationGranted = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            backgroundVoiceStatus?.text = when {
                enabled && !micGranted ->
                    "Background listening is enabled in settings, but microphone permission is missing. Press Start to grant it again."
                enabled && !notificationGranted ->
                    "Background listening is enabled, but Android notification permission is off. Enable notifications so the ongoing listening status and Stop control remain visible."
                enabled ->
                    "Background listening is enabled. Use the ongoing Android notification to stop it."
                else ->
                    "Background listening is OFF. The microphone is not kept active in the background."
            }
        }
        root.addView(Button(this).apply {
            text = "START BACKGROUND WAKE-WORD LISTENING"
            setOnClickListener {
                val requested = mutableListOf<String>()
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requested.add(Manifest.permission.RECORD_AUDIO)
                }
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    requested.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (requested.isNotEmpty()) {
                    requestPermissions(requested.toTypedArray(), REQUEST_BACKGROUND_VOICE)
                } else {
                    startBackgroundVoiceFromSettings()
                }
            }
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "STOP BACKGROUND LISTENING"
            setOnClickListener {
                val preferenceSaved = preferences.edit()
                    .putBoolean("voice_background_enabled", false).commit()
                if (!preferenceSaved) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "settings.background_voice_stop_preference",
                        IllegalStateException("Could not durably save the background voice stop preference.")
                    )
                }
                // This is a stop request, not a new foreground-service start.
                // Calling startForegroundService(ACTION_STOP) can trigger Android's
                // foreground-start deadline even though this branch immediately stops.
                stopService(
                    Intent(this@SettingsActivity,
                        com.idraak.quantum.core.IdraakWakeWordService::class.java)
                )
                refreshStatus()
            }
        }, matchWrap().apply { topMargin = dp(8) })
        refreshStatus()
    }

    private fun startBackgroundVoiceFromSettings() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            backgroundVoiceStatus?.text = "Microphone permission is required. Background listening was not started."
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            backgroundVoiceStatus?.text = "Notification permission is required for visible background listening."
            return
        }
        if (!com.idraak.quantum.core.IdraakWakeWordService.canShowForegroundNotification(this)) {
            backgroundVoiceStatus?.text = "Enable Idraak app notifications and the Background Voice notification channel in Android Settings."
            try {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                )
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext,
                    "settings.open_voice_notification_settings",
                    error
                )
            }
            return
        }
        if (!com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile()) {
            backgroundVoiceStatus?.text = "Enroll your owner voice before enabling background listening."
            android.app.AlertDialog.Builder(this)
                .setTitle("OWNER VOICE SETUP")
                .setMessage("Idraak will ignore background commands until your three voice samples are enrolled.")
                .setNegativeButton("CANCEL", null)
                .setPositiveButton("ENROLL") { _, _ ->
                    startActivity(Intent(this, OwnerVoiceEnrollmentActivity::class.java))
                }
                .show()
            return
        }
        try {
            check(
                preferences.edit()
                    .putBoolean("voice_background_enabled", true)
                    .putBoolean("voice_microphone_prompted", true)
                    .commit()
            ) { "Could not durably save the background voice opt-in." }
            val intent = Intent(this, com.idraak.quantum.core.IdraakWakeWordService::class.java)
                .setAction(com.idraak.quantum.core.IdraakWakeWordService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            backgroundVoiceStatus?.text = "Background listening start requested. Check the ongoing Android notification for microphone status and Stop."
        } catch (error: Exception) {
            preferences.edit().putBoolean("voice_background_enabled", false).commit()
            IdraakDiagnostics.recordNonFatal(applicationContext, "settings.background_voice_start", error)
            backgroundVoiceStatus?.text = "Background listening could not start: " +
                (error.message ?: "Android restriction")
        }
    }

    private fun requestRuntimePermissions() {
        val requested = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requested.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requested.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (requested.isEmpty()) {
            ReminderPermissionRecovery.restorePendingIfAllowed(this)
            updatePermissionStatus()
            return
        }
        requestPermissions(requested.toTypedArray(), REQUEST_REQUIRED_PERMISSIONS)
    }

    private fun requestContactPermission() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            updatePermissionStatus()
            android.widget.Toast.makeText(this, "Contacts access is already enabled.", android.widget.Toast.LENGTH_SHORT).show()
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_CONTACTS_PERMISSION)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_FULL_CONTROLLER_SETUP) {
            val microphoneGranted =
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (microphoneGranted && notificationsGranted) {
                openAccessibilityForControllerSetup()
            } else {
                preferences.edit().putBoolean("controller_setup_pending", false).apply()
                controllerSetupStatus?.text =
                    "Hands-free setup منسوخ: microphone یا notification permission نہیں ملی۔"
            }
            updatePermissionStatus()
            refreshControllerSetupStatus()
            return
        }
        if (requestCode == REQUEST_BACKGROUND_VOICE) {
            val microphoneGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (microphoneGranted && notificationsGranted) {
                startBackgroundVoiceFromSettings()
            } else {
                preferences.edit()
                    .putBoolean("voice_background_enabled", false)
                    .putBoolean("voice_microphone_prompted", true)
                    .commit()
                backgroundVoiceStatus?.text =
                    "Background listening was not started because the required microphone or notification permission was denied."
            }
            updatePermissionStatus()
            return
        }
        if (requestCode == REQUEST_REQUIRED_PERMISSIONS || requestCode == REQUEST_CONTACTS_PERMISSION) {
            ReminderPermissionRecovery.restorePendingIfAllowed(this)
            updatePermissionStatus()
        }
    }

    private fun permissionStatusSummary(): String {
        val microphone = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "GRANTED" else "NOT GRANTED"
        val contacts = if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) "GRANTED" else "NOT GRANTED"
        val notifications = when {
            Build.VERSION.SDK_INT < 33 -> "NOT REQUIRED AS A RUNTIME PROMPT ON THIS ANDROID VERSION"
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED -> "GRANTED"
            else -> "NOT GRANTED"
        }
        // Notification listener access is a separate special Android setting,
        // not the POST_NOTIFICATIONS runtime permission shown above.
        val notificationAccess = if (isNotificationAccessEnabled()) "ENABLED" else "NOT ENABLED"
        val accessibility = if (isAccessibilityEnabled()) "ENABLED" else "NOT ENABLED"
        val accessibilityConnection = if (IdraakAccessibilityService.isConnected()) "CONNECTED" else "NOT CONNECTED"
        val backgroundVoice = if (
            preferences.getBoolean("voice_background_enabled", false)
        ) "ON" else "OFF"
        val defaultHome = if (isDefaultHomeLauncher()) "IDRAAK" else "NOT SET"
        val installUnknownApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (packageManager.canRequestPackageInstalls()) "ALLOWED" else "NOT ALLOWED"
        } else {
            "NOT REQUIRED ON THIS ANDROID VERSION"
        }
        return "Microphone: $microphone\nContacts: $contacts\nNotifications (runtime prompt): $notifications\nNotification Access (special setting): $notificationAccess\nAccessibility setting: $accessibility\nAccessibility service connection: $accessibilityConnection\nBackground voice setting: $backgroundVoice\nDefault Home app: $defaultHome\nInstall unknown apps: $installUnknownApps\n\nAutomatically granted app capabilities:\n• Internet access\n• Network connection status\n• Foreground service declaration\n• Start after device boot declaration"
    }

    private fun updatePermissionStatus() {
        if (!::permissionStatus.isInitialized) return
        permissionStatus.text = permissionStatusSummary()
    }

    private fun showPermissionStatusDialog() {
        return try {
            updatePermissionStatus()
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle("IDRAAK PERMISSION STATUS")
                .setMessage(permissionStatusSummary())
                .setPositiveButton("REFRESH", null)
                .setNegativeButton("CLOSE", null)
                .create()

            // Refresh the current dialog in place; do not stack a second dialog.
            dialog.setOnShowListener {
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    updatePermissionStatus()
                    val refreshedSummary = permissionStatusSummary()
                    dialog.setMessage(refreshedSummary)
                    IdraakDiagnostics.recordEvent(
                        applicationContext,
                        "settings.permission_status_refreshed"
                    )
                }
            }
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "settings.permission_status_checked"
            )
            dialog.show()
            Unit
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext, "settings.permission_status_dialog", error
            )
            android.widget.Toast.makeText(
                this,
                "Permission status could not be displayed. See Diagnostics.",
                android.widget.Toast.LENGTH_LONG
            ).show()
            Unit
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, IdraakAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }


    private fun isNotificationAccessEnabled(): Boolean {
        val expected = ComponentName(this, com.idraak.quantum.core.IdraakNotificationListenerService::class.java)
            .flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }

    private fun addNotificationControlSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "NOTIFICATION MEMORY AGENT"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(28), dp(0), dp(8))
        }, matchWrap())
        val status = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(8))
            text = if (isNotificationAccessEnabled()) {
                "Notification access: ENABLED"
            } else {
                "Notification access: NOT ENABLED"
            }
        }
        notificationAccessStatusView = status
        root.addView(status, matchWrap())
        root.addView(TextView(this).apply {
            text = "Only apps you select below will be added to local notification history. Idraak applies best-effort filters for credentials and financial details, but no text filter can guarantee that every sensitive message is detected. Stored entries remain on this phone and can be cleared here."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "CHOOSE APPS FOR NOTIFICATION MEMORY"
            setOnClickListener { showNotificationAppPicker(status) }
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "OPEN ANDROID NOTIFICATION ACCESS"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "notification.settings_open",
                        error
                    )
                    status.text = "Android Notification Access settings could not be opened."
                }
            }
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "CLEAR SAVED NOTIFICATION HISTORY"
            setOnClickListener {
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("CLEAR NOTIFICATION HISTORY?")
                    .setMessage("This permanently clears the notification history stored by Idraak on this phone.")
                    .setNegativeButton("CANCEL", null)
                    .setPositiveButton("CLEAR") { _, _ ->
                        val store = NotificationEventStore(this@SettingsActivity)
                        val deleted = try {
                            store.clearAll()
                        } catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(
                                applicationContext,
                                "notification.history_clear",
                                error
                            )
                            -1
                        } finally {
                            try {
                                store.close()
                            } catch (error: Exception) {
                                IdraakDiagnostics.recordNonFatal(
                                    applicationContext,
                                    "notification.history_clear_cleanup",
                                    error
                                )
                            }
                        }
                        if (deleted < 0) {
                            status.text = "Notification history could not be cleared. See Diagnostics."
                            android.widget.Toast.makeText(
                                this@SettingsActivity,
                                "Could not clear saved notifications.",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            return@setPositiveButton
                        }
                        status.text = "Notification access: " +
                            if (isNotificationAccessEnabled()) "ENABLED" else "NOT ENABLED"
                        android.widget.Toast.makeText(
                            this@SettingsActivity,
                            "Cleared " + deleted + " saved notifications.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                    .show()
            }
        }, matchWrap().apply { topMargin = dp(8) })
    }

    private fun showNotificationAppPicker(status: TextView) {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            packageManager.queryIntentActivities(launcherIntent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .sortedBy { it.loadLabel(packageManager).toString().lowercase(Locale.ROOT) }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "notification.app_picker", error)
            emptyList()
        }
        if (apps.isEmpty()) {
            status.text = "No selectable apps were found."
            return
        }
        val saved = NotificationAppAllowlist.selectedPackages(this)
        val labels = apps.map { it.loadLabel(packageManager).toString() }.toTypedArray()
        val checked = BooleanArray(apps.size) { index ->
            apps[index].activityInfo.packageName in saved
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("SELECT NOTIFICATION APPS")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE") { _, _ ->
                val selected = apps.mapIndexedNotNull { index, info ->
                    if (checked[index]) info.activityInfo.packageName else null
                }.toSet()
                // Revoke future capture first. Even if history cleanup fails, removed
                // apps must stop contributing new notification content immediately.
                if (!NotificationAppAllowlist.setSelectedPackages(this, selected)) {
                    status.text = "Could not save notification app selection. Existing consent remains unchanged."
                    return@setPositiveButton
                }

                val revokedPackages = saved - selected
                var historyCleanupFailed = false
                if (revokedPackages.isNotEmpty()) {
                    val store = NotificationEventStore(applicationContext)
                    try {
                        store.removePackages(revokedPackages)
                        IdraakDiagnostics.recordEvent(
                            applicationContext,
                            "notification.allowlist_revoked_history_removed"
                        )
                    } catch (error: Exception) {
                        historyCleanupFailed = true
                        IdraakDiagnostics.recordNonFatal(
                            applicationContext,
                            "notification.allowlist_revoke_cleanup",
                            error
                        )
                    } finally {
                        try {
                            store.close()
                        } catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(
                                applicationContext,
                                "notification.allowlist_revoke_cleanup_close",
                                error
                            )
                        }
                    }
                }
                status.text = if (historyCleanupFailed) {
                    "Selection saved: new notifications from removed apps are blocked, but their previously stored history could not be erased. Use CLEAR SAVED NOTIFICATION HISTORY above to remove the remaining stored records."
                } else {
                    "Notification access: " +
                        (if (isNotificationAccessEnabled()) "ENABLED" else "NOT ENABLED") +
                        " • Selected apps: " + selected.size
                }
            }
            .show()
    }

    private fun addVoiceControlSection(root: LinearLayout) {
        val voicePicker = Spinner(this)
        val voiceStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(8))
            text = "Checking installed Urdu voices…"
        }
        root.addView(TextView(this).apply {
            text = "INSTALLED URDU VOICE"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(4), dp(10), dp(4), dp(4))
        }, matchWrap())
        root.addView(voicePicker, matchWrap())
        root.addView(voiceStatus, matchWrap())
        val previewVoiceButton = Button(this).apply {
            text = "TEST SELECTED URDU VOICE"
            isEnabled = false
        }
        root.addView(previewVoiceButton, matchWrap())
        var availableVoiceNames: List<String> = emptyList()
        var voiceSelectionReady = false
        val savedVoiceName = preferences.getString("voice_tts_name", null)
        voiceDiscoveryEngine = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS && !isFinishing && !isDestroyed) {
                val voices = voiceDiscoveryEngine?.voices ?: emptySet()
                val urduVoices = voices.filter { it.locale.language.equals("ur", ignoreCase = true) }
                    .sortedBy { it.name.lowercase(Locale.ROOT) }
                availableVoiceNames = urduVoices.map { it.name }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (urduVoices.isEmpty()) {
                        voiceStatus.text = "No installed Urdu TTS voice was found on this phone. Use Android Text-to-Speech settings to install one."
                        voicePicker.isEnabled = false
                    } else {
                        val labels = urduVoices.map { voice ->
                            val quality = when (voice.quality) {
                                android.speech.tts.Voice.QUALITY_VERY_HIGH -> "Very high"
                                android.speech.tts.Voice.QUALITY_HIGH -> "High"
                                android.speech.tts.Voice.QUALITY_NORMAL -> "Normal"
                                android.speech.tts.Voice.QUALITY_LOW -> "Low"
                                android.speech.tts.Voice.QUALITY_VERY_LOW -> "Very low"
                                else -> "Quality unknown"
                            }
                            "${voice.name} — $quality"
                        }
                        voicePicker.adapter = ArrayAdapter(
                            this@SettingsActivity,
                            android.R.layout.simple_spinner_dropdown_item,
                            labels
                        )
                        val selectedIndex = availableVoiceNames.indexOf(savedVoiceName).takeIf { it >= 0 } ?: 0
                        voicePicker.setSelection(selectedIndex, false)
                        voiceSelectionReady = true
                        previewVoiceButton.isEnabled = true
                        voiceStatus.text = "Only voices already installed in Android are listed. Selection stays on this device."
                    }
                    voicePicker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                        override fun onItemSelected(
                            parent: android.widget.AdapterView<*>?,
                            view: android.view.View?,
                            position: Int,
                            id: Long
                        ) {
                            if (voiceSelectionReady && position in availableVoiceNames.indices) {
                                if (saveSetting("settings.voice_selection_save") {
                                    preferences.edit().putString("voice_tts_name", availableVoiceNames[position]).apply()
                                }) {
                                    voiceStatus.text = "Voice saved. It will be used for the next Idraak speech session."
                                } else {
                                    voiceStatus.text = "Could not save the selected voice. See Diagnostics."
                                }
                            }
                        }
                    }
                }
            } else if (!isFinishing && !isDestroyed) {
                runOnUiThread {
                    voiceStatus.text = "Android Text-to-Speech engine is unavailable. Check your phone's TTS settings."
                    voicePicker.isEnabled = false
                    previewVoiceButton.isEnabled = false
                }
            }
        }
        previewVoiceButton.setOnClickListener {
            val engine = voiceDiscoveryEngine
            val selectedIndex = voicePicker.selectedItemPosition
            val selectedName = availableVoiceNames.getOrNull(selectedIndex)
            val selectedVoice = engine?.voices?.firstOrNull { it.name == selectedName }
            if (engine == null || selectedVoice == null) {
                voiceStatus.text = "Selected Urdu voice is not available. Refresh the voice list from Android TTS settings."
                return@setOnClickListener
            }

            val voiceResult = engine.setVoice(selectedVoice)
            if (voiceResult != TextToSpeech.SUCCESS) {
                voiceStatus.text = "Android could not activate this voice. Try another installed Urdu voice."
                return@setOnClickListener
            }
            engine.setSpeechRate(
                preferences.getFloat("voice_speech_rate", 1.0f).coerceIn(0.7f, 1.3f)
            )
            engine.setPitch(
                preferences.getFloat("voice_pitch", 1.0f).coerceIn(0.7f, 1.3f)
            )
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            voiceStatus.text = "Urdu voice preview is playing…"
                        }
                    }
                }

                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            voiceStatus.text = "Voice preview finished. You can try another installed Urdu voice."
                        }
                    }
                }

                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            voiceStatus.text = "Voice preview failed. Check Android Text-to-Speech settings."
                        }
                    }
                }
            })
            voiceStatus.text = "Starting Urdu voice preview…"
            val result = engine.speak(
                "السلام علیکم، میں ادراک ہوں۔ آپ کی منتخب کردہ آواز کا یہ ایک نمونہ ہے۔",
                TextToSpeech.QUEUE_FLUSH,
                null,
                "idraak-urdu-voice-preview"
            )
            if (result == TextToSpeech.ERROR) {
                voiceStatus.text = "Voice preview could not start. Check Android Text-to-Speech settings."
            }
        }
        root.addView(Button(this).apply {
            text = "OPEN ANDROID TEXT-TO-SPEECH SETTINGS"
            setOnClickListener {
                val intent = Intent("com.android.settings.TTS_SETTINGS")
                try {
                    startActivity(intent)
                } catch (_: Exception) {
                    IdraakDiagnostics.recordEvent(
                        applicationContext,
                        "expected_android_tts_settings_target_unavailable"
                    )
                    try {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(
                            applicationContext,
                            "settings.android_tts_settings_launch",
                            error
                        )
                        voiceStatus.text = "Android Settings could not be opened. Please open Settings manually."
                    }
                }
            }
        }, matchWrap().apply { topMargin = dp(6) })
        root.addView(TextView(this).apply {
            text = "IDRAAK VOICE — OFFLINE SETTINGS"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(28), dp(0), dp(8))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Adjust the installed Urdu voice on this phone. These controls work offline. They do not clone your voice; a real voice clone needs a separate model and a privacy-reviewed setup."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }, matchWrap())

        val rateLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(4), dp(8), dp(4), dp(2))
        }
        root.addView(rateLabel, matchWrap())
        val rate = SeekBar(this).apply {
            max = 60
            progress = (((preferences.getFloat("voice_speech_rate", 1.0f) - 0.7f) / 0.01f).toInt()).coerceIn(0, 60)
        }
        fun updateRate(progress: Int) {
            val value = 0.7f + progress.coerceIn(0, 60) * 0.01f
            rateLabel.text = "Speech speed: " + String.format(java.util.Locale.US, "%.2fx", value)
            saveSetting("settings.voice_speed_save") {
                preferences.edit().putFloat("voice_speech_rate", value).apply()
            }
        }
        rate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateRate(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        root.addView(rate, matchWrap())
        updateRate(rate.progress)

        val pitchLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(4), dp(8), dp(4), dp(2))
        }
        root.addView(pitchLabel, matchWrap())
        val pitch = SeekBar(this).apply {
            max = 60
            progress = (((preferences.getFloat("voice_pitch", 1.0f) - 0.7f) / 0.01f).toInt()).coerceIn(0, 60)
        }
        fun updatePitch(progress: Int) {
            val value = 0.7f + progress.coerceIn(0, 60) * 0.01f
            pitchLabel.text = "Voice pitch: " + String.format(java.util.Locale.US, "%.2fx", value)
            saveSetting("settings.voice_pitch_save") {
                preferences.edit().putFloat("voice_pitch", value).apply()
            }
        }
        pitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updatePitch(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        root.addView(pitch, matchWrap())
        updatePitch(pitch.progress)

        root.addView(TextView(this).apply {
            text = "Saved settings apply when Idraak starts its next speech session."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(6), dp(4), dp(12))
        }, matchWrap())
    }

    private fun releaseVoiceDiscoveryEngine() {
        val engine = voiceDiscoveryEngine
        voiceDiscoveryEngine = null
        try { engine?.stop() } catch (_: Exception) { }
        try { engine?.shutdown() } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                "settings.voice_discovery_cleanup",
                error
            )
        }
    }

    override fun onDestroy() {
        releaseVoiceDiscoveryEngine()
        super.onDestroy()
    }


    private fun addAvatarAnimationSection(root: LinearLayout) {
        val selectedLabel = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(6), dp(4), dp(4))
        }
        fun refreshSelectionLabel() {
            val selected = preferences.getString("avatar_animation_set", "combined")
                ?.takeIf { it in setOf("set1", "set2", "combined", "portrait") } ?: "combined"
            val label = when (selected) {
                "set1" -> "SET 1 — Expressions"
                "set2" -> "SET 2 — Natural movements"
                "portrait" -> "PORTRAIT — Full-body movement"
                else -> "COMBINED — Both sets"
            }
            val resourceId = resources.getIdentifier(
                "idraak_avatar_$selected", "raw", packageName
            )
            selectedLabel.text = if (resourceId != 0) {
                "Selected character animation: $label"
            } else {
                "Selected: $label — animation file is not installed yet; static artwork is shown."
            }
        }
        root.addView(TextView(this).apply {
            text = "CHARACTER ANIMATION"
            textSize = 13f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(dp(0), dp(18), dp(0), dp(4))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Choose Expressions, Natural Movements, the combined set, or the full-body portrait loop. The selected set is saved on this device."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }, matchWrap())
        refreshSelectionLabel()
        root.addView(selectedLabel, matchWrap())
        fun addChoice(label: String, value: String) {
            root.addView(Button(this).apply {
                text = label
                setOnClickListener {
                    val resourceId = resources.getIdentifier(
                        "idraak_avatar_$value", "raw", packageName
                    )
                    if (resourceId == 0) {
                        selectedLabel.text =
                            "Animation asset for $label is not installed. The current artwork remains unchanged."
                        android.widget.Toast.makeText(
                            this@SettingsActivity,
                            "This animation file has not been added to the app yet.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        return@setOnClickListener
                    }
                    val saved = saveSetting("settings.avatar_animation_save") {
                        preferences.edit().putString("avatar_animation_set", value).apply()
                    }
                    if (saved) {
                        refreshSelectionLabel()
                        android.widget.Toast.makeText(
                            this@SettingsActivity,
                            "Character animation selection saved.",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        selectedLabel.text = "Could not save animation selection. See Diagnostics."
                    }
                }
            }, matchWrap().apply { topMargin = dp(6) })
        }
        addChoice("USE SET 1 — EXPRESSIONS", "set1")
        addChoice("USE SET 2 — MOVEMENTS", "set2")
        addChoice("USE BOTH — COMBINED", "combined")
        addChoice("USE PORTRAIT — FULL BODY", "portrait")
    }

    private fun addThemeButton(root: LinearLayout, label: String, accent: Int, background: Int) {
        root.addView(Button(this).apply {
            text = label
            setTextColor(Color.BLACK)
            setBackgroundColor(accent)
            setOnClickListener {
                if (saveSetting("settings.theme_save") {
                    preferences.edit()
                        .putInt("accent", accent)
                        .putInt("background", background)
                        .apply()
                }) render()
            }
        }, matchWrap().apply { topMargin = dp(10) })
    }

    private fun saveSetting(component: String, action: () -> Unit): Boolean {
        return try {
            action()
            true
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, component, error)
            false
        }
    }

    private fun openSettingsTarget(intent: Intent, component: String, failureMessage: String) {
        try {
            startActivity(intent)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, component, error)
            android.widget.Toast.makeText(
                this,
                failureMessage,
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    companion object {
        private const val REQUEST_REQUIRED_PERMISSIONS = 4301
        private const val REQUEST_CONTACTS_PERMISSION = 4302
        private const val REQUEST_BACKGROUND_VOICE = 4303
        private const val REQUEST_FULL_CONTROLLER_SETUP = 4304
    }
}