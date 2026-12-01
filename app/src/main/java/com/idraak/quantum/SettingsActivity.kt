package com.idraak.quantum

import android.Manifest
import android.app.Activity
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

class SettingsActivity : androidx.fragment.app.FragmentActivity() {
    private val preferences by lazy { getSharedPreferences("idraak_settings", MODE_PRIVATE) }
    private lateinit var permissionStatus: TextView
    private lateinit var geminiKeyInput: EditText
    private lateinit var geminiModelInput: EditText
    private var voiceDiscoveryEngine: TextToSpeech? = null

    private var settingsAuthorized = false
    private var reauthenticationRequired = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsAuthorized = !com.idraak.quantum.core.AppLockManager(this).isEnabled()
        if (settingsAuthorized) render() else showSettingsUnlockScreen()
    }

    override fun onResume() {
        super.onResume()
        if (reauthenticationRequired &&
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            reauthenticationRequired = false
            settingsAuthorized = false
            showSettingsUnlockScreen()
        }
        if (settingsAuthorized) {
            // Returning from Android App Settings may grant notifications without a permission callback.
            ReminderPermissionRecovery.restorePendingIfAllowed(this)
            if (::permissionStatus.isInitialized) updatePermissionStatus()
        }
    }

    override fun onStop() {
        if (settingsAuthorized &&
            !isFinishing &&
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            reauthenticationRequired = true
            settingsAuthorized = false
        }
        super.onStop()
    }

    private fun showSettingsUnlockScreen() {
        settingsAuthorized = false
        val lockManager = com.idraak.quantum.core.AppLockManager(this)
        if (!lockManager.isEnabled()) {
            settingsAuthorized = true
            render()
            return
        }
        val background = preferences.getInt("background", Color.rgb(5, 10, 23))
        val accent = preferences.getInt("accent", Color.rgb(67, 218, 255))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 32, 28, 32)
            setBackgroundColor(background)
        }
        root.addView(TextView(this).apply {
            text = "IDRAAK PRIVATE SETTINGS"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(accent)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "نجی سیٹنگز کھولنے کے لیے اپنی شناخت کی تصدیق کریں"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 16, 0, 18)
        }, matchWrap())
        val passwordInput = EditText(this).apply {
            hint = "App password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(16, 14, 16, 14)
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(passwordInput, matchWrap())
        val status = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(255, 130, 130))
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 4)
        }
        root.addView(status, matchWrap())
        root.addView(Button(this).apply {
            text = "UNLOCK SETTINGS"
            setOnClickListener {
                val entered = passwordInput.text.toString().toCharArray()
                val valid = try { lockManager.verify(entered) }
                finally { entered.fill('\u0000') }
                if (valid) {
                    settingsAuthorized = true
                    render()
                } else {
                    passwordInput.text.clear()
                    status.text = "پاس ورڈ درست نہیں۔ دوبارہ کوشش کریں۔"
                }
            }
        }, matchWrap().apply { topMargin = 12 })

        if (preferences.getBoolean("face_unlock_enabled", false)) {
            root.addView(Button(this).apply {
                text = "UNLOCK WITH DEVICE BIOMETRIC"
                setOnClickListener {
                    val availability = BiometricManager.from(this@SettingsActivity)
                        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    if (availability != BiometricManager.BIOMETRIC_SUCCESS) {
                        status.text = "اس فون میں biometric دستیاب نہیں۔ App password استعمال کریں۔"
                    } else {
                        val prompt = BiometricPrompt(
                            this@SettingsActivity,
                            mainExecutor,
                            object : BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(
                                    result: BiometricPrompt.AuthenticationResult
                                ) {
                                    settingsAuthorized = true
                                    render()
                                }
                                override fun onAuthenticationError(
                                    errorCode: Int,
                                    errString: CharSequence
                                ) {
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
                            .setNegativeButtonText("USE PASSWORD")
                            .build()
                        prompt.authenticate(promptInfo)
                    }
                }
            }, matchWrap().apply { topMargin = 8 })
        }
        root.addView(Button(this).apply {
            text = "BACK TO IDRAAK"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = 16 })
        setContentView(root)
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 32, 24, 24)
            setBackgroundColor(preferences.getInt("background", Color.rgb(5, 10, 23)))
        }
        root.addView(TextView(this).apply {
            text = "IDRAAK CONTROL CENTER"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 0, 0, 10)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "PERSONALIZATION  •  DEVICE ACCESS  •  PRIVACY"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(0, 0, 0, 26)
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "CHOOSE YOUR CORE THEME"
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 8, 0, 4)
        }, matchWrap())
        addThemeButton(root, "QUANTUM CYAN", Color.rgb(67, 218, 255), Color.rgb(5, 10, 23))
        addThemeButton(root, "NEBULA VIOLET", Color.rgb(183, 132, 255), Color.rgb(12, 8, 27))
        addThemeButton(root, "EMERALD CORE", Color.rgb(91, 235, 170), Color.rgb(4, 18, 17))
        addThemeButton(root, "SOLAR GOLD", Color.rgb(255, 202, 92), Color.rgb(24, 17, 5))
        addThemeButton(root, "CRIMSON PULSE", Color.rgb(255, 105, 125), Color.rgb(25, 6, 13))
        addThemeButton(root, "ARCTIC BLUE", Color.rgb(145, 205, 255), Color.rgb(5, 15, 29))
        addThemeButton(root, "ROSE QUARTZ", Color.rgb(255, 164, 205), Color.rgb(27, 10, 20))
        addThemeButton(root, "OBSIDIAN LIME", Color.rgb(190, 240, 92), Color.rgb(10, 15, 5))
        addVoiceControlSection(root)
        addNotificationControlSection(root)

        root.addView(Button(this).apply {
            text = "SET UP OFFLINE URDU NEURAL VOICE"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, OfflineUrduNeuralVoiceActivity::class.java))
            }
        }, matchWrap().apply { topMargin = 10 })

        root.addView(Button(this).apply {
            text = "OPEN CRASH & ERROR REPORTS"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, DiagnosticsActivity::class.java))
            }
        }, matchWrap().apply { topMargin = 10 })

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
        }, matchWrap().apply { topMargin = 16 })


        root.addView(TextView(this).apply {
            text = "HYBRID APP PLUGIN MANAGER"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 28, 0, 8)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Discover installed apps, connect only after your approval, and disconnect whenever you want. Unsupported apps continue to use Android intents and Accessibility where available."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 4, 4, 8)
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "OPEN APP PLUGIN MANAGER"
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, PluginManagerActivity::class.java))
            }
        }, matchWrap())

        addAppLockSection(root)
        addReleaseSigningSection(root)

        root.addView(TextView(this).apply {
            text = "GEMINI BRAIN (OPTIONAL)"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 26, 0, 8)
        }, matchWrap())
        geminiKeyInput = EditText(this).apply {
            hint = "Paste your own Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(geminiKeyInput, matchWrap())
        root.addView(Button(this).apply {
            text = "GET GEMINI API KEY — OPEN GOOGLE AI STUDIO"
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/app/apikey")))
            }
        }, matchWrap().apply { topMargin = 8 })
        root.addView(TextView(this).apply {
            text = "How to get your key: 1) Open Google AI Studio. 2) Sign in to your Google account. 3) Open API keys and choose Create API key. 4) Copy the key and paste it above, then tap SAVE GEMINI SETTINGS. Keep the key private. Check Google AI Studio usage and billing before using paid services."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 6, 4, 12)
        }, matchWrap())
        geminiModelInput = EditText(this).apply {
            hint = "Gemini model (default: " + GeminiBrainClient.DEFAULT_MODEL + ")"
            setText(preferences.getString("gemini_model", GeminiBrainClient.DEFAULT_MODEL))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(geminiModelInput, matchWrap().apply { topMargin = 8 })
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
        }, matchWrap().apply { topMargin = 8 })
        root.addView(Button(this).apply {
            text = "REMOVE SAVED GEMINI KEY"
            setOnClickListener {
                GeminiKeyStore(this@SettingsActivity).clear()
                geminiKeyInput.text.clear()
                android.widget.Toast.makeText(this@SettingsActivity, "Gemini key removed.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, matchWrap().apply { topMargin = 6 })
        root.addView(TextView(this).apply {
            text = "Gemini settings are saved for future integration. In the current offline-first build, Gemini is not called: unknown commands remain on this device and ask for clarification. Phone actions are handled only by Idraak's offline engine."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 8, 4, 14)
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "IDRAAK PERMISSION MANAGER"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 30, 0, 8)
        }, matchWrap())

        permissionStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.rgb(22, 34, 54))
        }
        root.addView(permissionStatus, matchWrap())
        updatePermissionStatus()

        root.addView(Button(this).apply {
            text = "REQUEST REQUIRED APP PERMISSIONS"
            setOnClickListener { requestRuntimePermissions() }
        }, matchWrap().apply { topMargin = 10 })
        root.addView(Button(this).apply {
            text = "ENABLE CONTACT ACCESS FOR CALLS"
            setOnClickListener { requestContactPermission() }
        }, matchWrap().apply { topMargin = 8 })
        root.addView(Button(this).apply {
            text = "ENABLE ACCESSIBILITY CONTROL"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }, matchWrap().apply { topMargin = 8 })
        root.addView(Button(this).apply {
            text = "OPEN IDRAAK SYSTEM PERMISSIONS"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                })
            }
        }, matchWrap().apply { topMargin = 8 })
        root.addView(Button(this).apply {
            text = "CHECK PERMISSION STATUS"
            setOnClickListener { showPermissionStatusDialog() }
        }, matchWrap().apply { topMargin = 8 })
        root.addView(TextView(this).apply {
            text = "Android keeps control of sensitive permissions. Idraak only requests permissions needed for its features; Accessibility must be enabled by you in Android Settings."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 12, 4, 12)
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "BACK TO IDRAAK"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = 12 })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
    }

    private fun addAppLockSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "APP LOCK & PRIVACY"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 28, 0, 8)
        }, matchWrap())
        val manager = com.idraak.quantum.core.AppLockManager(this)
        root.addView(TextView(this).apply {
            text = if (manager.isEnabled()) "App Lock: ENABLED" else "App Lock: NOT SET"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(12, 10, 12, 10)
            setBackgroundColor(Color.rgb(22, 34, 54))
        }, matchWrap())
        root.addView(Button(this).apply {
            text = if (manager.isEnabled()) "CHANGE APP PASSWORD" else "SET APP PASSWORD"
            setOnClickListener { showSetAppPasswordDialog() }
        }, matchWrap().apply { topMargin = 8 })
        val biometricAvailable = BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
        val biometricEnabled = preferences.getBoolean("face_unlock_enabled", false)
        root.addView(Button(this).apply {
            text = if (biometricEnabled) "DISABLE FACE / BIOMETRIC UNLOCK"
                else "ENABLE FACE / BIOMETRIC UNLOCK"
            isEnabled = biometricAvailable || biometricEnabled
            setOnClickListener {
                if (!biometricAvailable && !biometricEnabled) {
                    android.widget.Toast.makeText(
                        this@SettingsActivity,
                        "इस फोन में compatible biometric enrollment उपलब्ध नहीं है। पहले Android Settings में Face/Fingerprint सेट करें।",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                } else {
                    if (saveSetting("settings.biometric_preference_save") {
                        preferences.edit().putBoolean("face_unlock_enabled", !biometricEnabled).apply()
                    }) render()
                }
            }
        }, matchWrap().apply { topMargin = 8 })
        root.addView(TextView(this).apply {
            text = "Biometric verification is handled by Android. If this phone supports face unlock, Android may show it; otherwise it may use its enrolled fingerprint or another supported biometric. Idraak never receives or stores your face image. If you forget your password, biometric verification lets you RESET it; the old password cannot be read back because only its salted hash is stored."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 8, 4, 12)
        }, matchWrap())
        if (manager.isEnabled()) {
            root.addView(Button(this).apply {
                text = "TURN OFF APP LOCK"
                setOnClickListener { showDisableAppLockDialog() }
            }, matchWrap().apply { topMargin = 6 })
        }
        root.addView(TextView(this).apply {
            text = "Set a password of 6–64 characters. Idraak stores only a salted PBKDF2 verification hash, not the password itself. If biometric recovery is enabled, verify with Android biometrics to reset a forgotten password."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 8, 4, 12)
        }, matchWrap())
    }

    private fun showSetAppPasswordDialog() {
        val manager = com.idraak.quantum.core.AppLockManager(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 12, 24, 4)
        }
        val current = if (manager.isEnabled()) EditText(this).apply {
            hint = "Current password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else null
        if (current != null) layout.addView(current, matchWrap())
        val first = EditText(this).apply {
            hint = "New password (6–64 characters)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val second = EditText(this).apply {
            hint = "Confirm new password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(first, matchWrap())
        layout.addView(second, matchWrap().apply { topMargin = 8 })
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("SET IDRAAK APP PASSWORD")
            .setMessage("The password is never displayed again after saving.")
            .setView(layout)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldChars = current?.text?.toString()?.toCharArray()
                val newText = first.text.toString()
                val confirmText = second.text.toString()
                val oldValid = oldChars == null || manager.verify(oldChars)
                oldChars?.fill('\u0000')
                when {
                    !oldValid -> android.widget.Toast.makeText(this, "Current password is incorrect.", android.widget.Toast.LENGTH_LONG).show()
                    newText.length !in 6..64 -> android.widget.Toast.makeText(this, "Use 6–64 characters.", android.widget.Toast.LENGTH_LONG).show()
                    newText != confirmText -> android.widget.Toast.makeText(this, "Passwords do not match.", android.widget.Toast.LENGTH_LONG).show()
                    else -> {
                        val chars = newText.toCharArray()
                        val saved = manager.setPassword(chars)
                        chars.fill('\u0000')
                        if (saved) {
                            android.widget.Toast.makeText(this, "App password saved on this device.", android.widget.Toast.LENGTH_LONG).show()
                            dialog.dismiss()
                            render()
                        } else {
                            android.widget.Toast.makeText(this, "Could not save app password.", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showDisableAppLockDialog() {
        val manager = com.idraak.quantum.core.AppLockManager(this)
        val input = EditText(this).apply {
            hint = "Current app password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("TURN OFF APP LOCK")
            .setMessage("Enter your current password to disable the lock.")
            .setView(input)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("TURN OFF", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chars = input.text.toString().toCharArray()
                val valid = manager.verify(chars)
                chars.fill('\u0000')
                if (valid) {
                    manager.disable()
                    dialog.dismiss()
                    android.widget.Toast.makeText(this, "App Lock disabled.", android.widget.Toast.LENGTH_SHORT).show()
                    render()
                } else {
                    input.text.clear()
                    android.widget.Toast.makeText(this, "Password incorrect.", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun addReleaseSigningSection(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "RELEASE SIGNING & SELF-UPDATES"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 28, 0, 8)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "This is a developer publishing credential, not an app password. Idraak never receives or reads it. Create and keep your signing keystore privately, then add these four values as GitHub Actions Secrets: IDRAAK_KEYSTORE_BASE64, IDRAAK_KEYSTORE_PASSWORD, IDRAAK_KEY_ALIAS, IDRAAK_KEY_PASSWORD. Do not paste them into Idraak, chat, source code, or a public file. GitHub uses them only to sign official release APKs."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 8, 4, 10)
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "OPEN GITHUB RELEASE SECRETS"
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://github.com/sameer83y-png/Upload-IDRAAK-QUANTUM-CORE-v1.2.0-/settings/secrets/actions"
                )))
            }
        }, matchWrap())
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
        val accessibility = if (isAccessibilityEnabled()) "ENABLED" else "NOT ENABLED"
        val installUnknownApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (packageManager.canRequestPackageInstalls()) "ALLOWED" else "NOT ALLOWED"
        } else {
            "NOT REQUIRED ON THIS ANDROID VERSION"
        }
        return "Microphone: $microphone\nContacts: $contacts\nNotifications: $notifications\nAccessibility control: $accessibility\nInstall unknown apps: $installUnknownApps\n\nAutomatically granted app capabilities:\n• Internet access\n• Network connection status\n• Foreground service declaration\n• Start after device boot declaration"
    }

    private fun updatePermissionStatus() {
        if (!::permissionStatus.isInitialized) return
        permissionStatus.text = permissionStatusSummary()
    }

    private fun showPermissionStatusDialog() {
        val summary = permissionStatusSummary()
        updatePermissionStatus()
        android.app.AlertDialog.Builder(this)
            .setTitle("IDRAAK PERMISSION STATUS")
            .setMessage(summary)
            .setPositiveButton("REFRESH") { _, _ ->
                updatePermissionStatus()
                showPermissionStatusDialog()
            }
            .setNegativeButton("CLOSE", null)
            .show()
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
            setPadding(0, 28, 0, 8)
        }, matchWrap())
        val status = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(4, 4, 4, 8)
            text = if (isNotificationAccessEnabled()) {
                "Notification access: ENABLED"
            } else {
                "Notification access: NOT ENABLED"
            }
        }
        root.addView(status, matchWrap())
        root.addView(TextView(this).apply {
            text = "Only apps you select below will be added to local notification history. Idraak applies best-effort filters for credentials and financial details, but no text filter can guarantee that every sensitive message is detected. Stored entries remain on this phone and can be cleared here."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 4, 4, 10)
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
                        val deleted = NotificationEventStore(this@SettingsActivity).clearAll()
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
        }, matchWrap().apply { topMargin = 8 })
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
                NotificationAppAllowlist.setSelectedPackages(this, selected)
                status.text = "Notification access: " +
                    (if (isNotificationAccessEnabled()) "ENABLED" else "NOT ENABLED") +
                    " • Selected apps: " + selected.size
            }
            .show()
    }

    private fun addVoiceControlSection(root: LinearLayout) {
        val voicePicker = Spinner(this)
        val voiceStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(4, 4, 4, 8)
            text = "Checking installed Urdu voices…"
        }
        root.addView(TextView(this).apply {
            text = "INSTALLED URDU VOICE"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(4, 10, 4, 4)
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
        }, matchWrap().apply { topMargin = 6 })
        root.addView(TextView(this).apply {
            text = "IDRAAK VOICE — OFFLINE SETTINGS"
            textSize = 15f
            setTextColor(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            setPadding(0, 28, 0, 8)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Adjust the installed Urdu voice on this phone. These controls work offline. They do not clone your voice; a real voice clone needs a separate model and a privacy-reviewed setup."
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(4, 4, 4, 10)
        }, matchWrap())

        val rateLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(4, 8, 4, 2)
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
            setPadding(4, 8, 4, 2)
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
            setPadding(4, 6, 4, 12)
        }, matchWrap())
    }

    override fun onDestroy() {
        super.onDestroy()
        // Release the temporary engine used to inspect installed voices.
        voiceDiscoveryEngine?.stop()
        voiceDiscoveryEngine?.shutdown()
        voiceDiscoveryEngine = null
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
        }, matchWrap().apply { topMargin = 10 })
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

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    companion object {
        private const val REQUEST_REQUIRED_PERMISSIONS = 4301
        private const val REQUEST_CONTACTS_PERMISSION = 4302
    }
}