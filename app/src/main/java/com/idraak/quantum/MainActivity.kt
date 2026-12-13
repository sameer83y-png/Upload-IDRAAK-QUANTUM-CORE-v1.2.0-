package com.idraak.quantum

import android.Manifest
import android.app.KeyguardManager
import android.os.Build
import androidx.fragment.app.FragmentActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import java.util.concurrent.Executor
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.IntentFilter
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.ScrollView
import android.widget.FrameLayout
import android.speech.tts.UtteranceProgressListener
import com.idraak.quantum.core.AndroidActionExecutor
import com.idraak.quantum.core.LocalMemoryStore
import com.idraak.quantum.core.NotificationEventStore
import com.idraak.quantum.core.ConversationHistoryStore
import com.idraak.quantum.core.OfflineCommandEngine
import com.idraak.quantum.core.OnDeviceVoiceController
import com.idraak.quantum.core.IdraakAccessibilityService
import com.idraak.quantum.core.ActionRecoveryPolicy
import com.idraak.quantum.core.GeminiBrainClient
import com.idraak.quantum.core.GeminiKeyStore
import com.idraak.quantum.core.LearnedCommandStore
import com.idraak.quantum.core.CodeLearningEngine
import com.idraak.quantum.core.ReminderReceiver
import com.idraak.quantum.core.ReminderPermissionRecovery
import com.idraak.quantum.core.IdraakCommandProcessor
import com.idraak.quantum.core.LauncherShortcutPolicy
import com.idraak.quantum.core.VoiceBackgroundPolicy
import com.idraak.quantum.core.OwnerVoiceVerifier
import com.idraak.quantum.core.OwnerVoiceVerificationResult
import java.util.concurrent.Executors
import java.util.Locale
import java.util.Calendar

class MainActivity : FragmentActivity() {
    companion object {
        private const val REQUEST_MICROPHONE = 4201
        private const val REQUEST_BACKGROUND_VOICE_PERMISSIONS = 4205
        private const val REQUEST_CONTACTS = 4203
        private const val REQUEST_DEVICE_CREDENTIAL = 4204
    }

    private val commandEngine = OfflineCommandEngine()
    private val memoryStore by lazy { LocalMemoryStore(applicationContext) }
    private val historyStore by lazy { ConversationHistoryStore(applicationContext) }
    private val learnedCommandStore by lazy { LearnedCommandStore(applicationContext) }
    private val codingEngine by lazy { CodeLearningEngine() }
    private val geminiExecutor = Executors.newSingleThreadExecutor()
    private val commandExecutor = Executors.newSingleThreadExecutor()
    private lateinit var actionExecutor: AndroidActionExecutor
    private lateinit var responseView: TextView
    private lateinit var commandInput: EditText
    private var voiceController: OnDeviceVoiceController? = null
    private val ownerVoiceVerifier by lazy { OwnerVoiceVerifier(applicationContext) }
    @Volatile private var activeVoiceFamilyMemberId: String? = null
    @Volatile private var activeVoiceFamilyMemberName: String? = null
    private var launcherSurface: HomeLauncherView? = null
    private var speechOutput: TextToSpeech? = null
    private var speechOutputReady = false
    private var greetingPending = true
    // Keep the command result visible after Urdu speech finishes.
    @Volatile private var responseHudState = "idle"
    private var startBackgroundAfterPermission = false
    private var notificationPermissionRequestInProgress = false
    private var pendingContactCommand: String? = null
    private var isLocked = false
    private var appLockStatusView: TextView? = null
    private var lockOnReturn = false
    private var deviceCredentialInProgress = false
    private var biometricPromptInProgress = false
    @Volatile private var pendingNotificationAnnouncementIds: List<Long> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (com.idraak.quantum.core.AppLockManager(this).isEnabled()) {
            showAppUnlockScreen()
        } else {
            initializeIdraak()
        }
    }

    override fun onStart() {
        super.onStart()
        IdraakDiagnostics.recordEvent(applicationContext, "main_activity_visible")
        val appLockEnabled = com.idraak.quantum.core.AppLockManager(this).isEnabled()

        // Apply App Lock changes made in Settings as soon as this activity returns.
        // This also releases any old UI/audio state before showing the locked surface.
        if (appLockEnabled && !isLocked && ::commandInput.isInitialized) {
            showAppUnlockScreen()
            return
        }
        // If the user disabled App Lock in Settings, do not leave the main screen
        // stranded on the old lock surface.
        if (!appLockEnabled && isLocked) {
            lockOnReturn = false
            initializeIdraak()
            return
        }

        // onStop() destroys one-shot microphone capture when the app is backgrounded.
        // Recreate it when the activity becomes visible again so the voice button works
        // after returning from another app.
        if (!isLocked && ::commandInput.isInitialized && voiceController == null) {
            voiceController = createVoiceController()
        }
        // Re-arm an explicitly enabled background listener after Settings or a
        // temporary private-screen flow has released the microphone.
        refreshBackgroundVoiceState()
    }

    override fun onStop() {
        super.onStop()
        greetingPending = true
        IdraakDiagnostics.recordEvent(applicationContext, "main_activity_backgrounded")
        // One-shot voice input belongs to the visible activity. Never leave its
        // microphone capture running after the user backgrounds Idraak.
        voiceController?.destroy()
        voiceController = null

        if (!isFinishing &&
            !deviceCredentialInProgress &&
            !biometricPromptInProgress &&
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            // Lock the command surface immediately before the unlock screen is shown on return.
            lockOnReturn = true
            isLocked = true
            speechOutput?.stop()
            speechOutput?.shutdown()
            speechOutput = null
            speechOutputReady = false
            // Pause the wake-word service while the UI is locked so Owner Voice can
            // use the microphone. Service teardown preserves the user's opt-in; it
            // resumes after Owner unlocks unless the user manually stopped listening.
            stopService(Intent(this, com.idraak.quantum.core.IdraakWakeWordService::class.java))
        }
    }

    override fun onRestart() {
        super.onRestart()
        if (lockOnReturn && com.idraak.quantum.core.AppLockManager(this).isEnabled()) {
            lockOnReturn = false
            showAppUnlockScreen()
        }
    }

    private fun showAppUnlockScreen() {
        isLocked = true
        if (isBackgroundVoiceEnabled()) {
            stopService(Intent(this, com.idraak.quantum.core.IdraakWakeWordService::class.java))
        }
        voiceController?.destroy()
        voiceController = null
        speechOutput?.stop()
        speechOutput?.shutdown()
        speechOutput = null
        speechOutputReady = false
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val background = preferences.getInt("background", Color.rgb(5, 10, 23))
        val accent = preferences.getInt("accent", Color.rgb(67, 218, 255))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            setBackgroundColor(background)
        }
        root.addView(TextView(this).apply {
            text = "IDRAAK LOCKED"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(accent)
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Owner کی آواز سے Idraak کھولیں"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(0), dp(16), dp(0), dp(18))
        }, matchWrap())
        val status = TextView(this).apply {
            text = "واضح آواز میں دو سیکنڈ سے زیادہ بولیں۔"
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(10), dp(0), dp(4))
        }
        root.addView(status, matchWrap())
        appLockStatusView = status
        root.addView(Button(this).apply {
            text = "UNLOCK WITH OWNER VOICE"
            setOnClickListener {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    status.text = "Owner Voice Unlock کے لیے Microphone permission درکار ہے۔"
                    return@setOnClickListener
                }
                isEnabled = false
                status.text = "Owner کی آواز چیک ہو رہی ہے…"
                Thread({
                    val verification = try {
                        val audio = OwnerVoiceVerifier.captureVerificationSample(applicationContext)
                        ownerVoiceVerifier.verifyDetailed(audio)
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(applicationContext, "app_lock.owner_voice_capture", error)
                        OwnerVoiceVerificationResult.UNAVAILABLE
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        isEnabled = true
                        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            status.text = "Idraak پس منظر میں چلا گیا تھا۔ واپس آ کر دوبارہ تصدیق کریں۔"
                            return@runOnUiThread
                        }
                        when (verification) {
                            OwnerVoiceVerificationResult.MATCH -> initializeIdraak()
                            OwnerVoiceVerificationResult.MISMATCH -> status.text = "آواز Owner سے میچ نہیں ہوئی۔ Idraak لاک ہے۔"
                            OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO -> status.text = "آواز واضح نہیں ملی۔ دوبارہ کوشش کریں۔"
                            OwnerVoiceVerificationResult.UNAVAILABLE -> status.text =
                                if (com.idraak.quantum.core.AppLockManager(this@MainActivity).hasDeviceCredentialFallback()) {
                                    "Voice verification دستیاب نہیں۔ Device PIN، Pattern یا Password استعمال کریں۔"
                                } else {
                                    "Owner Voice دستیاب نہیں۔ Android Settings میں محفوظ فون PIN، Pattern یا Password بنائیں، پھر واپس آئیں۔"
                                }
                        }
                    }
                }, "idraak-app-lock-voice").start()
            }
        }, matchWrap().apply { topMargin = dp(12) })
        if (BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS) {
            root.addView(Button(this).apply {
                text = "UNLOCK WITH DEVICE BIOMETRIC"
                setOnClickListener {
                    authenticateBiometric(
                        title = "Unlock Idraak",
                        subtitle = "Use the biometric enrolled on this phone",
                        onSuccess = { initializeIdraak() },
                        onError = { message -> status.text = message }
                    )
                }
            }, matchWrap().apply { topMargin = dp(8) })
        }
        if (com.idraak.quantum.core.AppLockManager(this).hasDeviceCredentialFallback()) {
            root.addView(Button(this).apply {
                text = "UNLOCK WITH DEVICE PIN / PATTERN"
                setOnClickListener { requestDeviceCredentialUnlock(status) }
            }, matchWrap().apply { topMargin = dp(8) })
        }
        setContentView(root)
    }

    private fun requestDeviceCredentialUnlock(status: TextView) {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        val credentialIntent = keyguard?.createConfirmDeviceCredentialIntent(
            "Unlock Idraak",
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
            IdraakDiagnostics.recordNonFatal(applicationContext, "app_lock.device_credential", error)
            status.text = "فون کا Device Lock تصدیق صفحہ نہیں کھل سکا۔"
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_DEVICE_CREDENTIAL) return
        deviceCredentialInProgress = false
        lockOnReturn = false
        if (resultCode == RESULT_OK) {
            appLockStatusView = null
            initializeIdraak()
        } else {
            appLockStatusView?.text = "Device Lock تصدیق مکمل نہیں ہوئی۔ Idraak لاک ہے۔"
        }
    }

    private fun authenticateBiometric(
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val biometricManager = BiometricManager.from(this)
        val availability = biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        if (availability != BiometricManager.BIOMETRIC_SUCCESS) {
            onError("इस फोन में biometric उपलब्ध नहीं۔ Device PIN، Pattern یا Password سے unlock کریں۔")
            return
        }
        val executor: Executor = mainExecutor
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                biometricPromptInProgress = false
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    lockOnReturn = false
                    onSuccess()
                } else {
                    onError("Unlock مکمل نہیں ہوا کیونکہ Idraak پس منظر میں چلا گیا تھا۔ دوبارہ تصدیق کریں۔")
                }
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                biometricPromptInProgress = false
                onError(errString.toString())
            }
            override fun onAuthenticationFailed() {
                onError("Biometric match नहीं हुआ। दोबारा कोशिश करें।")
            }
        })
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("CANCEL")
            .build()
        biometricPromptInProgress = true
        try {
            prompt.authenticate(promptInfo)
        } catch (error: Exception) {
            biometricPromptInProgress = false
            IdraakDiagnostics.recordNonFatal(applicationContext, "app_lock.biometric_prompt", error)
            onError(
                if (com.idraak.quantum.core.AppLockManager(this).hasDeviceCredentialFallback()) {
                    "Biometric prompt نہیں کھل سکا۔ Device PIN، Pattern یا Password استعمال کریں۔"
                } else {
                    "Biometric prompt نہیں کھل سکا۔ Android Settings میں محفوظ فون PIN، Pattern یا Password بنائیں۔"
                }
            )
        }
    }

    private fun createVoiceController(): OnDeviceVoiceController {
        lateinit var controller: OnDeviceVoiceController
        controller = OnDeviceVoiceController(
            this,
            onText = { spoken ->
                runOnUiThread {
                    // Ignore queued callbacks from a controller that was stopped or replaced.
                    // A result must never execute after Idraak has moved to the background.
                    if (voiceController === controller &&
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                        !isLocked && !isFinishing && !isDestroyed &&
                        ::commandInput.isInitialized
                    ) {
                        commandInput.setText(spoken)
                        val verifiedFamilySpeakerId = activeVoiceFamilyMemberId
                        val verifiedFamilySpeakerName = activeVoiceFamilyMemberName
                        activeVoiceFamilyMemberId = null
                        activeVoiceFamilyMemberName = null
                        executeCommand(spoken, verifiedFamilySpeakerId, verifiedFamilySpeakerName)
                    }
                }
            },
            onStatus = { status ->
                runOnUiThread {
                    if (voiceController === controller &&
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                        !isLocked && ::responseView.isInitialized
                    ) {
                        responseView.text = status
                        val lower = status.lowercase(Locale.ROOT)
                        val hudState = when {
                            lower.contains("سمجھ رہا") || lower.contains("processing") -> "processing"
                            lower.contains("اب بولیں") ||
                                lower.contains("وائس تیار") ||
                                lower.contains("پہلے سے سنی جا رہی") ||
                                lower.contains("سن رہا") ||
                                lower.contains("سن رہی") ||
                                lower.contains("listening") -> "listening"
                            lower.contains("خرابی") || lower.contains("نہیں ہو سکی") -> "error"
                            else -> "idle"
                        }
                        launcherSurface?.setState(hudState, status)
                    }
                }
            },
            // Apply the same owner-speaker gate used by background conversations before
            // Whisper receives manual-capture audio or any command can execute.
            onAudioCaptured = { samples ->
                when (ownerVoiceVerifier.verifyDetailed(samples)) {
                    OwnerVoiceVerificationResult.MATCH -> {
                        activeVoiceFamilyMemberId = null
                        activeVoiceFamilyMemberName = null
                        true
                    }
                    OwnerVoiceVerificationResult.MISMATCH -> {
                        val familyMember = try { ownerVoiceVerifier.identifyFamilyMember(samples) }
                        catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(applicationContext, "manual_voice.family_identification", error)
                            null
                        }
                        if (familyMember != null) {
                            activeVoiceFamilyMemberId = familyMember.id
                            activeVoiceFamilyMemberName = familyMember.displayName
                            IdraakDiagnostics.recordEvent(applicationContext, "manual_voice_family_member_verified")
                            true
                        } else {
                            activeVoiceFamilyMemberId = null
                            activeVoiceFamilyMemberName = null
                            showManualVoiceGateStatus("آواز Owner یا رجسٹرڈ Family Member سے میچ نہیں ہوئی۔")
                            IdraakDiagnostics.recordEvent(applicationContext, "manual_voice_unknown_speaker")
                            false
                        }
                    }
                    OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO -> {
                        activeVoiceFamilyMemberId = null
                        activeVoiceFamilyMemberName = null
                        showManualVoiceGateStatus("آواز واضح نہیں تھی۔ دوبارہ صاف بولیں۔")
                        IdraakDiagnostics.recordEvent(applicationContext, "manual_voice_owner_audio_insufficient")
                        false
                    }
                    OwnerVoiceVerificationResult.UNAVAILABLE -> {
                        activeVoiceFamilyMemberId = null
                        activeVoiceFamilyMemberName = null
                        showManualVoiceGateStatus("Voice verification دستیاب نہیں۔ پہلے Owner Voice درج کریں۔")
                        IdraakDiagnostics.recordEvent(applicationContext, "manual_voice_owner_verification_unavailable")
                        false
                    }
                }
            }
        )
        return controller
    }

    private fun showManualVoiceGateStatus(message: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && !isLocked && ::responseView.isInitialized) {
                responseView.text = message
                launcherSurface?.setState("error", message)
            }
        }
    }

    private fun initializeIdraak() {
        isLocked = false
        actionExecutor = AndroidActionExecutor(this)
        voiceController = createVoiceController()
        speechOutput = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                applySavedSpeechSettings()
                speechOutput?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        runOnUiThread { launcherSurface?.setState("speaking", "") }
                    }
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == "idraak-notification-summary") {
                            markNotificationSummaryAnnounced()
                        }
                        runOnUiThread { launcherSurface?.setState(responseHudState, "") }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        IdraakDiagnostics.recordEvent(applicationContext, "expected_device_tts_utterance_failed")
                        runOnUiThread { launcherSurface?.setState(responseHudState, "") }
                    }
                })
                runOnUiThread { greetIfPending() }
            } else {
                IdraakDiagnostics.recordEvent(applicationContext, "expected_device_tts_initialization_unavailable")
            }
        }
        buildDashboard()
        IdraakDiagnostics.recordEvent(applicationContext, "main_dashboard_initialized")
        requestNotificationPermissionIfNeeded()
        refreshBackgroundVoiceState()
        checkForUpdatesAutomatically()
    }

    private fun greetIfPending() {
        if (!greetingPending || !speechOutputReady || isLocked || isFinishing || isDestroyed) return
        greetingPending = false
        speakUrdu(
            "السلام علیکم! کیسے ہیں آپ؟ آج کیا کرنا ہے؟ کوئی کام کروانا ہے یا بس بات کرنی ہے؟ بتائیے، میں سن رہا ہوں۔"
        )
        announcePendingNotifications()
    }


    /** Reads newly captured, privacy-filtered notifications when the user returns. */
    private fun announcePendingNotifications() {
        if (!speechOutputReady || isLocked || isFinishing || isDestroyed) return
        // Never speak private notification content while Android's keyguard is active.
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked == true) return
        val store = NotificationEventStore(applicationContext)
        try {
            val pending = store.pending(8)
            if (pending.isEmpty()) return
            val message = buildString {
                append("آپ کی غیر موجودگی میں کچھ نئی اطلاعات آئیں۔ ")
                pending.forEachIndexed { index, event ->
                    val time = java.text.SimpleDateFormat("HH:mm", Locale.ROOT)
                        .format(java.util.Date(event.postedAt))
                    append("اطلاع ")
                    append(index + 1)
                    append("، وقت ")
                    append(time)
                    append("، ایپ ")
                    append(event.appLabel)
                    append("۔ ")
                    append(event.title)
                    if (event.body.isNotBlank()) {
                        append("۔ ")
                        append(event.body)
                    }
                    append("۔ ")
                }
                if (pending.size == 8) append("مزید اطلاعات محفوظ ہو سکتی ہیں۔ ")
            }
            pendingNotificationAnnouncementIds = pending.map { it.id }
            val result = speechOutput?.speak(
                message,
                TextToSpeech.QUEUE_ADD,
                null,
                "idraak-notification-summary"
            ) ?: TextToSpeech.ERROR
            if (result != TextToSpeech.SUCCESS) {
                pendingNotificationAnnouncementIds = emptyList()
                IdraakDiagnostics.recordEvent(applicationContext, "notification.summary_speech_rejected")
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "notification.summary", error)
        } finally {
            store.close()
        }
    }

    /** Marks notification entries only after Android TTS confirms the full summary finished. */
    private fun markNotificationSummaryAnnounced() {
        val ids = pendingNotificationAnnouncementIds
        if (ids.isEmpty()) return
        try {
            val store = NotificationEventStore(applicationContext)
            try {
                store.markAnnounced(ids)
                pendingNotificationAnnouncementIds = emptyList()
            } finally {
                store.close()
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "notification.summary_mark_announced", error)
        }
    }

    /**
     * Checks the official release feed once per day and downloads a verified update.
     * Android still displays its own installer confirmation; Idraak never installs silently.
     */
    private fun checkForUpdatesAutomatically() {
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = preferences.getLong("last_auto_update_check", 0L)
        if (now - lastCheck < 24L * 60L * 60L * 1000L) return
        preferences.edit().putLong("last_auto_update_check", now).apply()

        Thread {
            val update = try {
                com.idraak.quantum.core.IdraakAutoUpdater(this)
                    .checkAndDownload(BuildConfig.VERSION_NAME)
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext,
                    "updates.automatic_check",
                    error
                )
                null
            }
            if (update != null) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(this)
                        .setTitle("Idraak update ready: " + update.version)
                        .setMessage("A new official update was downloaded and passed its SHA-256, package and signing checks. Android will ask you to approve installation.")
                        .setNegativeButton("LATER", null)
                        .setPositiveButton("INSTALL") { _, _ ->
                            try {
                                val opened = com.idraak.quantum.core.IdraakAutoUpdater(this).install(update)
                                if (!opened) {
                                    AlertDialog.Builder(this)
                                        .setMessage("Allow Idraak to install apps in Android Settings, then reopen Idraak to continue.")
                                        .setPositiveButton("OK", null)
                                        .show()
                                }
                            } catch (error: Exception) {
                                IdraakDiagnostics.recordNonFatal(applicationContext, "updates.automatic_install_prompt", error)
                                AlertDialog.Builder(this)
                                    .setMessage(error.message ?: "Could not open Android installer.")
                                    .setPositiveButton("OK", null)
                                    .show()
                            }
                        }
                        .show()
                }
            }
        }.start()
    }

    private fun buildDashboard() {
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)

        // These backing objects are retained for command execution and spoken status.
        // They are deliberately not attached to the home surface: the launcher has no text.
        commandInput = EditText(this)
        responseView = TextView(this).apply {
            text = ""
            visibility = View.GONE
        }

        val frame = FrameLayout(this).apply {
            tag = "idraak_launcher_root"
            setBackgroundColor(Color.rgb(5, 10, 23))
            isFocusable = true
            isFocusableInTouchMode = true
        }
        launcherSurface = HomeLauncherView(this)
        var swipeStartY = 0f
        launcherSurface?.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeStartY = event.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val distance = swipeStartY - event.y
                    if (distance > 90f * resources.displayMetrics.density) {
                        showAppDrawer(frame)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        frame.addView(
            launcherSurface,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        addMovableLauncherIcon(
            frame = frame,
            iconResource = android.R.drawable.ic_menu_preferences,
            description = "Idraak settings",
            preferenceKey = "launcher_settings",
            alignBottom = false
        ) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        addMovableLauncherIcon(
            frame = frame,
            iconResource = android.R.drawable.ic_menu_sort_by_size,
            description = "Open app drawer",
            preferenceKey = "launcher_apps",
            alignBottom = true
        ) {
            showAppDrawer(frame)
        }

        preferences.getStringSet("launcher_pinned_packages", emptySet())
            .orEmpty()
            .toList()
            .sorted()
            .forEachIndexed { index, packageName ->
                addPinnedAppShortcut(frame, packageName, index)
            }

        launcherFolders().keys().asSequence().toList().sorted().forEach { folderName ->
            addMovableLauncherIcon(
                frame = frame,
                iconResource = android.R.drawable.ic_menu_agenda,
                description = "$folderName folder",
                preferenceKey = "launcher_folder_" + folderName.hashCode().toString(),
                alignBottom = false,
                viewTag = "idraak_folder:$folderName"
            ) {
                showLauncherFolder(folderName)
            }
        }

        setContentView(frame)
    }

    /**
     * Small round launcher shortcuts can be dragged anywhere on the home screen.
     * Their positions are stored locally in dp so the user can arrange the launcher
     * without relying on text labels or a touchscreen for normal assistant use.
     */
    private fun addMovableLauncherIcon(
        frame: FrameLayout,
        iconResource: Int,
        description: String,
        preferenceKey: String,
        alignBottom: Boolean,
        viewTag: String? = null,
        onActivate: () -> Unit
    ) {
        val density = resources.displayMetrics.density
        val size = (56f * density).toInt()
        val margin = 20f * density
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val savedX = preferences.getFloat("$preferenceKey.x", Float.NaN)
        val savedY = preferences.getFloat("$preferenceKey.y", Float.NaN)

        val button = android.widget.ImageButton(this).apply {
            if (viewTag != null) tag = viewTag
            contentDescription = description
            setImageResource(iconResource)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding((14 * density).toInt(), (14 * density).toInt(),
                (14 * density).toInt(), (14 * density).toInt())
            setColorFilter(preferences.getInt("accent", Color.rgb(67, 218, 255)))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xCC0A1930.toInt())
                setStroke((1.5f * density).toInt().coerceAtLeast(1),
                    preferences.getInt("accent", Color.rgb(67, 218, 255)))
            }
            setOnClickListener { onActivate() }
        }
        frame.addView(button, FrameLayout.LayoutParams(size, size))

        button.post {
            val maxX = (frame.width - size).coerceAtLeast(0).toFloat()
            val maxY = (frame.height - size).coerceAtLeast(0).toFloat()
            button.x = if (!savedX.isNaN()) (savedX * density).coerceIn(0f, maxX)
                else (maxX - margin).coerceAtLeast(0f)
            button.y = if (!savedY.isNaN()) (savedY * density).coerceIn(0f, maxY)
                else if (alignBottom) (maxY - margin).coerceAtLeast(0f) else margin
        }

        var downRawX = 0f
        var downRawY = 0f
        var originX = 0f
        var originY = 0f
        var moved = false
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    originX = view.x
                    originY = view.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (kotlin.math.abs(dx) > 5f * density ||
                        kotlin.math.abs(dy) > 5f * density
                    ) moved = true
                    if (moved) {
                        view.x = (originX + dx).coerceIn(
                            0f, (frame.width - view.width).coerceAtLeast(0).toFloat()
                        )
                        view.y = (originY + dy).coerceIn(
                            0f, (frame.height - view.height).coerceAtLeast(0).toFloat()
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        preferences.edit()
                            .putFloat("$preferenceKey.x", view.x / density)
                            .putFloat("$preferenceKey.y", view.y / density)
                            .apply()
                    } else {
                        view.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    /**
     * Adds a user-pinned installed app as a round, draggable home shortcut.
     * The package name and position are stored locally; the app is re-resolved
     * through PackageManager each time so stale shortcuts never crash the launcher.
     */
    private fun addPinnedAppShortcut(frame: FrameLayout, packageName: String, slot: Int) {
        val viewTag = "idraak_pinned_app:$packageName"
        if (frame.findViewWithTag<View>(viewTag) != null) return

        val appInfo = try {
            packageManager.getApplicationInfo(packageName, 0)
        } catch (error: Exception) {
            IdraakDiagnostics.recordEvent(applicationContext, "launcher.pinned_app_unavailable")
            return
        }
        val label = try {
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            packageName
        }
        val icon = try {
            packageManager.getApplicationIcon(appInfo)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "launcher.pinned_app_icon", error)
            return
        }

        val density = resources.displayMetrics.density
        val size = (56f * density).toInt()
        val margin = 20f * density
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val positionKey = LauncherShortcutPolicy.preferenceKey(packageName)
        val savedX = preferences.getFloat("$positionKey.x", Float.NaN)
        val savedY = preferences.getFloat("$positionKey.y", Float.NaN)
        val button = android.widget.ImageButton(this).apply {
            this.tag = viewTag
            contentDescription = "$label app shortcut"
            setImageDrawable(icon)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding((12 * density).toInt(), (12 * density).toInt(),
                (12 * density).toInt(), (12 * density).toInt())
            setColorFilter(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xCC0A1930.toInt())
                setStroke((1.5f * density).toInt().coerceAtLeast(1),
                    preferences.getInt("accent", Color.rgb(67, 218, 255)))
            }
            setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(packageName)
                if (launch == null) {
                    android.widget.Toast.makeText(
                        this@MainActivity, "App shortcut is no longer available.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                } else {
                    try {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(applicationContext, "launcher.pinned_app_launch", error)
                        android.widget.Toast.makeText(
                            this@MainActivity, "Could not open $label.",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
        frame.addView(button, FrameLayout.LayoutParams(size, size))
        button.post {
            val maxX = (frame.width - size).coerceAtLeast(0).toFloat()
            val maxY = (frame.height - size).coerceAtLeast(0).toFloat()
            val rows = ((maxY - margin).coerceAtLeast(0f) / (size + margin))
                .toInt().coerceAtLeast(1) + 1
            val column = slot / rows
            val row = slot % rows
            button.x = if (!savedX.isNaN()) (savedX * density).coerceIn(0f, maxX)
                else (margin + column * (size + margin)).coerceIn(0f, maxX)
            button.y = if (!savedY.isNaN()) (savedY * density).coerceIn(0f, maxY)
                else (margin + row * (size + margin)).coerceIn(0f, maxY)
        }

        var downRawX = 0f
        var downRawY = 0f
        var originX = 0f
        var originY = 0f
        var moved = false
        var longPressTriggered = false
        val longPressRunnable = Runnable {
            if (!moved && button.isPressed) {
                longPressTriggered = true
                showPinnedAppOptions(frame, packageName, label)
            }
        }
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    originX = view.x
                    originY = view.y
                    moved = false
                    longPressTriggered = false
                    view.isPressed = true
                    view.postDelayed(longPressRunnable, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (kotlin.math.abs(dx) > 8f * density ||
                        kotlin.math.abs(dy) > 8f * density
                    ) {
                        moved = true
                        view.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        view.x = (originX + dx).coerceIn(
                            0f, (frame.width - view.width).coerceAtLeast(0).toFloat()
                        )
                        view.y = (originY + dy).coerceIn(
                            0f, (frame.height - view.height).coerceAtLeast(0).toFloat()
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longPressRunnable)
                    view.isPressed = false
                    if (moved) {
                        preferences.edit()
                            .putFloat("$positionKey.x", view.x / density)
                            .putFloat("$positionKey.y", view.y / density)
                            .apply()
                    } else if (!longPressTriggered) {
                        view.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(longPressRunnable)
                    view.isPressed = false
                    true
                }
                else -> false
            }
        }
    }

    private fun launcherFolders(): org.json.JSONObject {
        val raw = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getString("launcher_folders_json", "{}") ?: "{}"
        return try {
            org.json.JSONObject(raw)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "launcher.folders_read", error)
            org.json.JSONObject()
        }
    }

    private fun saveLauncherFolders(folders: org.json.JSONObject) {
        getSharedPreferences("idraak_settings", MODE_PRIVATE).edit()
            .putString("launcher_folders_json", folders.toString())
            .apply()
    }

    private fun showPinnedAppOptions(frame: FrameLayout, packageName: String, label: String) {
        val options = arrayOf("Open app", "Create folder with this app", "Move to existing folder", "Remove from home", "Cancel")
        AlertDialog.Builder(this)
            .setTitle(label)
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> {
                        val launch = packageManager.getLaunchIntentForPackage(packageName)
                        if (launch != null) {
                            try { startActivity(launch) }
                            catch (error: Exception) {
                                IdraakDiagnostics.recordNonFatal(applicationContext, "launcher.long_press_open", error)
                            }
                        }
                    }
                    1 -> {
                        val input = EditText(this).apply {
                            hint = "Folder name"
                            setSingleLine(true)
                        }
                        AlertDialog.Builder(this)
                            .setTitle("CREATE APP FOLDER")
                            .setView(input)
                            .setNegativeButton("CANCEL", null)
                            .setPositiveButton("CREATE") { _, _ ->
                                val name = input.text.toString().trim()
                                if (name.isBlank()) {
                                    android.widget.Toast.makeText(this, "Enter a folder name.", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    val folders = launcherFolders()
                                    val folderAlreadyExists = folders.has(name)
                                    val members = folders.optJSONArray(name) ?: org.json.JSONArray()
                                    if ((0 until members.length()).any { members.optString(it) == packageName }) {
                                        android.widget.Toast.makeText(this, "App is already in this folder.", android.widget.Toast.LENGTH_SHORT).show()
                                    } else {
                                        members.put(packageName)
                                        folders.put(name, members)
                                        saveLauncherFolders(folders)
                                        removePinnedShortcut(frame, packageName)
                                        if (!folderAlreadyExists) {
                                            addMovableLauncherIcon(
                                                frame, android.R.drawable.ic_menu_agenda, "$name folder",
                                                "launcher_folder_" + name.hashCode().toString(), false,
                                                viewTag = "idraak_folder:$name"
                                            ) { showLauncherFolder(name) }
                                        }
                                        android.widget.Toast.makeText(this, if (folderAlreadyExists) "App moved into the existing folder." else "Folder created on the home screen.", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }.show()
                    }
                    2 -> moveAppIntoLauncherFolder(frame, packageName, label)
                    3 -> removePinnedShortcut(frame, packageName)
                }
            }.show()
    }

    private fun moveAppIntoLauncherFolder(frame: FrameLayout, packageName: String, label: String) {
        val folders = launcherFolders()
        val names = folders.keys().asSequence().toList().sorted()
        if (names.isEmpty()) {
            android.widget.Toast.makeText(this, "Create a folder first.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("MOVE $label TO FOLDER")
            .setItems(names.toTypedArray()) { _, index ->
                val folderName = names.getOrNull(index) ?: return@setItems
                val latest = launcherFolders()
                val members = latest.optJSONArray(folderName) ?: org.json.JSONArray()
                if ((0 until members.length()).any { members.optString(it) == packageName }) {
                    android.widget.Toast.makeText(this, "App is already in this folder.", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    members.put(packageName)
                    latest.put(folderName, members)
                    saveLauncherFolders(latest)
                    removePinnedShortcut(frame, packageName)
                    android.widget.Toast.makeText(this, "App moved into $folderName.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun removePinnedShortcut(frame: FrameLayout, packageName: String) {
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val updated = preferences.getStringSet("launcher_pinned_packages", emptySet())
            .orEmpty().toMutableSet()
        updated.remove(packageName)
        preferences.edit().putStringSet("launcher_pinned_packages", HashSet(updated)).apply()
        frame.findViewWithTag<View>("idraak_pinned_app:$packageName")?.let { frame.removeView(it) }
    }

    private fun showLauncherFolder(folderName: String) {
        val folders = launcherFolders()
        val members = folders.optJSONArray(folderName) ?: org.json.JSONArray()
        val rows = (0 until members.length()).map { members.optString(it) }.filter { it.isNotBlank() }
        val labels = rows.map { pkg ->
            try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
            catch (_: Exception) { pkg }
        }
        AlertDialog.Builder(this)
            .setTitle(folderName)
            .setItems(labels.toTypedArray()) { _, which ->
                val launch = rows.getOrNull(which)?.let { packageManager.getLaunchIntentForPackage(it) }
                if (launch != null) {
                    try { startActivity(launch) } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(applicationContext, "launcher.folder_open", error)
                    }
                }
            }
            .setNeutralButton("MANAGE") { _, _ ->
                val current = launcherFolders().optJSONArray(folderName) ?: org.json.JSONArray()
                val currentPackages = (0 until current.length()).map { current.optString(it) }
                val currentLabels = currentPackages.map { pkg ->
                    try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
                    catch (_: Exception) { pkg }
                }
                AlertDialog.Builder(this)
                    .setTitle("REMOVE APP FROM $folderName")
                    .setItems(currentLabels.toTypedArray()) { _, index ->
                        val latest = launcherFolders()
                        val updated = latest.optJSONArray(folderName) ?: org.json.JSONArray()
                        val target = currentPackages.getOrNull(index)
                        val kept = org.json.JSONArray()
                        for (i in 0 until updated.length()) {
                            val item = updated.optString(i)
                            if (item != target) kept.put(item)
                        }
                        latest.put(folderName, kept)
                        saveLauncherFolders(latest)
                        android.widget.Toast.makeText(this, "App removed from folder. Reopen folder to refresh.", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("CLOSE", null)
                    .show()
            }
            .setPositiveButton("DELETE FOLDER") { _, _ ->
                val latest = launcherFolders()
                latest.remove(folderName)
                saveLauncherFolders(latest)
                (window.decorView.findViewWithTag<View>("idraak_launcher_root") as? FrameLayout)
                    ?.findViewWithTag<View>("idraak_folder:$folderName")
                    ?.let { (it.parent as? ViewGroup)?.removeView(it) }
            }
            .setNegativeButton("CLOSE", null)
            .show()
    }

    /**
     * Opens the installed-app drawer from an upward swipe on the launcher surface.
     * Apps are discovered from Android's launcher activities; no fixed app list.
     */
    private fun showAppDrawer(frame: FrameLayout) {
        if (frame.findViewWithTag<View>("idraak_app_drawer") != null) return

        val overlay = LinearLayout(this).apply {
            tag = "idraak_app_drawer"
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(20))
            setBackgroundColor(Color.rgb(5, 12, 23))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "APP DRAWER"
            textSize = 21f
            setTextColor(Color.rgb(75, 255, 170))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            text = "CLOSE  ✕"
            setOnClickListener { frame.removeView(overlay) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        overlay.addView(header)

        val hint = TextView(this).apply {
            text = "Installed apps • tap to open • long-press to add to home"
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(dp(2), dp(8), dp(2), dp(14))
        }
        overlay.addView(hint)

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            packageManager.queryIntentActivities(launcherIntent, 0)
                .distinctBy { it.activityInfo.packageName }
                .sortedBy { it.loadLabel(packageManager).toString().lowercase(Locale.ROOT) }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "dashboard.launchable_apps_discovery", error)
            emptyList()
        }
        apps.forEach { info ->
            val packageName = info.activityInfo.packageName
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                setBackgroundColor(Color.rgb(17, 30, 47))
                setOnLongClickListener {
                    val settings = getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    val existing = settings.getStringSet("launcher_pinned_packages", emptySet())
                        .orEmpty().toSet()
                    if (packageName in existing) {
                        android.widget.Toast.makeText(
                            this@MainActivity, "Already on the Idraak home screen.",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        val updated = LauncherShortcutPolicy.add(
                            existing, packageName, this@MainActivity.packageName
                        )
                        if (updated == null) {
                            android.widget.Toast.makeText(
                                this@MainActivity, "Home screen shortcut limit reached.",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            settings.edit().putStringSet(
                                "launcher_pinned_packages", HashSet(updated)
                            ).apply()
                            addPinnedAppShortcut(frame, packageName, updated.indexOf(packageName))
                            android.widget.Toast.makeText(
                                this@MainActivity, "Added app to the home screen.",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    true
                }
                setOnClickListener {
                    val launch = packageManager.getLaunchIntentForPackage(packageName)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            startActivity(launch)
                        } catch (_: ActivityNotFoundException) {
                            IdraakDiagnostics.recordEvent(applicationContext, "expected_dashboard_app_launch_target_unavailable")
                            responseView.text = "یہ ایپ ابھی نہیں کھل سکی۔"
                        } catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(applicationContext, "dashboard.app_launch", error)
                            responseView.text = "یہ ایپ ابھی نہیں کھل سکی۔"
                        }
                    } else {
                        IdraakDiagnostics.recordEvent(applicationContext, "expected_dashboard_app_launch_intent_missing")
                        responseView.text = "اس ایپ کا launch option دستیاب نہیں۔"
                    }
                }
            }
            val icon = ImageView(this).apply {
                try { setImageDrawable(info.loadIcon(packageManager)) } catch (_: Exception) { }
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(14) })
            row.addView(TextView(this).apply {
                text = info.loadLabel(packageManager).toString()
                textSize = 15f
                setTextColor(Color.WHITE)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(7)
            })
        }
        if (apps.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "No launchable apps were found."
                setTextColor(Color.WHITE)
            })
        }
        val appScroll = ScrollView(this).apply {
            isFillViewport = false
            addView(list)
        }
        overlay.addView(appScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        frame.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequestInProgress = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4202)
        } else {
            // Also re-arm reminders that were held while notification permission was unavailable.
            ReminderPermissionRecovery.restorePendingIfAllowed(this)
        }
    }

    private fun startVoiceInput() {
        if (!VoiceBackgroundPolicy.shouldStartManualCapture(isBackgroundVoiceEnabled())) {
            responseView.text = "پس منظر وائس پہلے ہی مائیکروفون استعمال کر رہی ہے۔ Manual Mic استعمال کرنے سے پہلے Background Voice بند کریں۔"
            launcherSurface?.setState("listening", responseView.text.toString())
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
            return
        }
        voiceController?.start()
    }

    /** Background microphone listening is opt-in; a permission grant alone never enables it. */
    private fun isBackgroundVoiceEnabled(): Boolean =
        getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getBoolean("voice_background_enabled", false)

    private fun shouldStartBackgroundVoice(): Boolean =
        VoiceBackgroundPolicy.shouldAutoStart(
            enabled = isBackgroundVoiceEnabled(),
            unlocked = !isLocked,
            microphoneGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
            microphonePrompted = getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getBoolean("voice_microphone_prompted", false),
            notificationPermissionRequired = Build.VERSION.SDK_INT >= 33,
            notificationGranted = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
            ownerProfileAvailable = com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile(),
            notificationVisible = com.idraak.quantum.core.IdraakWakeWordService
                .canShowForegroundNotification(this)
        )

    private fun refreshBackgroundVoiceState() {
        if (isLocked || notificationPermissionRequestInProgress || startBackgroundAfterPermission) return
        val notificationVisible =
            com.idraak.quantum.core.IdraakWakeWordService.canShowForegroundNotification(this)
        if (isBackgroundVoiceEnabled() && !notificationVisible) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            stopService(Intent(this, com.idraak.quantum.core.IdraakWakeWordService::class.java))
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "background_voice_stopped_notification_no_longer_visible"
            )
            if (::responseView.isInitialized) {
                responseView.text = "Background listening stopped because its ongoing notification is disabled. Enable Idraak notifications before starting it again."
            }
            return
        }
        if (shouldStartBackgroundVoice()) startBackgroundVoice()
    }

    private fun startBackgroundVoice() {
        if (!com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile()) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            startBackgroundAfterPermission = false
            AlertDialog.Builder(this)
                .setTitle("OWNER VOICE REQUIRED")
                .setMessage("Background voice commands stay disabled until your Owner Voice profile is enrolled.")
                .setNegativeButton("CANCEL", null)
                .setPositiveButton("ENROLL OWNER VOICE") { _, _ ->
                    startActivity(Intent(this, OwnerVoiceEnrollmentActivity::class.java))
                }
                .show()
            return
        }
        // This method is called only by an explicit start request or an enabled auto-start path.
        // Persist intent before requesting permission so the grant callback can verify it.
        val preferenceSaved = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .edit()
            .putBoolean("voice_background_enabled", true)
            .putBoolean("voice_microphone_prompted", true)
            .commit()
        if (!preferenceSaved) {
            startBackgroundAfterPermission = false
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                "voice.background_preference_save",
                IllegalStateException("Could not durably save the background voice opt-in.")
            )
            responseView.text = "پس منظر وائس کی اجازت محفوظ نہیں ہو سکی؛ مائیکروفون شروع نہیں کیا گیا۔"
            return
        }
        val missingPermissions = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missingPermissions += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missingPermissions += Manifest.permission.POST_NOTIFICATIONS
        }
        if (missingPermissions.isNotEmpty()) {
            startBackgroundAfterPermission = true
            requestPermissions(
                missingPermissions.toTypedArray(),
                REQUEST_BACKGROUND_VOICE_PERMISSIONS
            )
            return
        }
        if (!com.idraak.quantum.core.IdraakWakeWordService.canShowForegroundNotification(this)) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            responseView.text = "پس منظر مائیکروفون شروع کرنے کے لیے Idraak کی ongoing notification فعال کریں۔"
            try {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                )
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext,
                    "voice.open_app_notification_settings",
                    error
                )
            }
            return
        }
        try {
            val serviceIntent = Intent(this, com.idraak.quantum.core.IdraakWakeWordService::class.java)
                .setAction(com.idraak.quantum.core.IdraakWakeWordService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            responseView.text = "پس منظر آواز فعال کرنے کی درخواست بھیج دی گئی۔ نوٹیفکیشن میں مائیکروفون کی حالت دیکھیں۔"
        } catch (error: Exception) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.background_start", error)
            IdraakDiagnostics.recordEvent(applicationContext, "background_voice_start_request_failed")
            responseView.text = "پس منظر وائس شروع نہیں ہو سکی: " + (error.message ?: "Android restriction")
        }
    }

    private fun stopBackgroundVoice() {
        try {
            val preferenceSaved = getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            if (!preferenceSaved) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext,
                    "voice.background_stop_preference",
                    IllegalStateException("Could not durably save the background voice stop preference.")
                )
            }
            stopService(Intent(this, com.idraak.quantum.core.IdraakWakeWordService::class.java))
            responseView.text = if (preferenceSaved) {
                "پس منظر میں سننا بند کرنے کی درخواست بھیج دی گئی۔"
            } else {
                "مائیکروفون سروس بند کرنے کی درخواست بھیج دی گئی، مگر Stop کی ترجیح محفوظ نہیں ہو سکی۔"
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.background_stop", error)
            responseView.text = "وائس سروس بند نہیں ہو سکی: " + (error.message ?: "نامعلوم خرابی")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BACKGROUND_VOICE_PERMISSIONS) {
            startBackgroundAfterPermission = false
            val microphoneGranted =
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (microphoneGranted && notificationsGranted && shouldStartBackgroundVoice()) {
                startBackgroundVoice()
            } else {
                getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    .edit().putBoolean("voice_background_enabled", false).commit()
                IdraakDiagnostics.recordEvent(
                    applicationContext,
                    if (!microphoneGranted) "background_voice_start_denied_microphone_permission"
                    else "background_voice_start_denied_notification_permission"
                )
                responseView.text = if (!microphoneGranted) {
                    "پس منظر وائس شروع نہیں ہوئی کیونکہ مائیکروفون کی اجازت نہیں ملی۔"
                } else {
                    "پس منظر وائس شروع نہیں ہوئی کیونکہ نوٹیفکیشن کی اجازت درکار ہے۔"
                }
            }
            return
        }
        if (requestCode == 4202) {
            notificationPermissionRequestInProgress = false
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                ReminderPermissionRecovery.restorePendingIfAllowed(this)
                refreshBackgroundVoiceState()
            } else if (isBackgroundVoiceEnabled()) {
                getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    .edit().putBoolean("voice_background_enabled", false).commit()
                IdraakDiagnostics.recordEvent(
                    applicationContext,
                    "background_voice_start_denied_notification_permission"
                )
                responseView.text =
                    "پس منظر وائس شروع نہیں ہوئی کیونکہ ongoing notification کی اجازت نہیں ملی۔"
            }
            return
        }
        if (requestCode == REQUEST_CONTACTS) {
            val pendingCommand = pendingContactCommand
            pendingContactCommand = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (!pendingCommand.isNullOrBlank()) executeCommand(pendingCommand)
            } else {
                responseView.text = "رابطے تلاش کرنے کے لیے Contacts permission درکار ہے۔ اجازت نہ ملنے پر رابطہ نہیں کھولا گیا۔"
            }
            return
        }
        if (requestCode == REQUEST_MICROPHONE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (startBackgroundAfterPermission) {
                    startBackgroundAfterPermission = false
                    if (shouldStartBackgroundVoice()) startBackgroundVoice()
                } else if (VoiceBackgroundPolicy.shouldStartManualCapture(isBackgroundVoiceEnabled())) {
                    val controller = voiceController ?: createVoiceController().also {
                        voiceController = it
                    }
                    controller.start()
                } else {
                    responseView.text = "پس منظر وائس پہلے ہی مائیکروفون استعمال کر رہی ہے۔ Manual Mic شروع نہیں کیا گیا۔"
                    launcherSurface?.setState("listening", responseView.text.toString())
                }
            } else {
                if (startBackgroundAfterPermission) {
                    getSharedPreferences("idraak_settings", MODE_PRIVATE)
                        .edit().putBoolean("voice_background_enabled", false).commit()
                    IdraakDiagnostics.recordEvent(
                        applicationContext,
                        "background_voice_start_denied_microphone_permission"
                    )
                }
                startBackgroundAfterPermission = false
                responseView.text = "مائیکروفون کی اجازت کے بغیر آواز نہیں سن سکتا۔"
            }
        }
    }

    private fun executeCommand(
        rawCommand: String,
        familySpeakerId: String? = null,
        familySpeakerName: String? = null
    ) {
        val command = rawCommand.trim()
        responseHudState = "idle"
        launcherSurface?.setState("processing", command)
        if (command.isBlank()) {
            responseView.text = "براہ کرم اپنا حکم لکھیں یا بولیں۔"
            launcherSurface?.setState("idle", responseView.text.toString())
            return
        }

        try {
            commandExecutor.execute {
                val processor = try {
                    IdraakCommandProcessor(applicationContext, { state, detail ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                responseHudState = state
                                launcherSurface?.setState(state, detail)
                            }
                        }
                    }, familySpeakerId, familySpeakerName)
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "main.command_processor_create",
                        error
                    )
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            responseHudState = "error"
                            launcherSurface?.setState("error", command)
                            responseView.text =
                                "کمانڈ پروسیس نہیں ہو سکی: " + (error.localizedMessage ?: "unknown error")
                        }
                    }
                    return@execute
                }

                try {
                    val processed = processor.process(command)
                    if (processed.response.startsWith("رابطے تلاش کرنے کے لیے Idraak کو Contacts permission دیں") &&
                        checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        processor.close()
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                pendingContactCommand = command
                                requestPermissions(
                                    arrayOf(Manifest.permission.READ_CONTACTS),
                                    REQUEST_CONTACTS
                                )
                            }
                        }
                        return@execute
                    }

                    // Handled commands record their exchange inside the processor.
                    // Unknown commands need their clarification response recorded here.
                    if (!processed.handled) {
                        processor.recordExchange(command, processed.response)
                    }
                    processor.close()
                    runOnUiThread {
                        if (isFinishing || isDestroyed || !::responseView.isInitialized) return@runOnUiThread
                        responseView.text = processed.response
                        speakUrdu(processed.response)
                    }
                } catch (error: Exception) {
                    try {
                        processor.close()
                    } catch (closeError: Exception) {
                        IdraakDiagnostics.recordNonFatal(
                            applicationContext,
                            "main.command_processor_close",
                            closeError
                        )
                    }
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "main.command_processing",
                        error
                    )
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && ::responseView.isInitialized) {
                            responseHudState = "error"
                            launcherSurface?.setState("error", command)
                            responseView.text =
                                "کمانڈ پروسیس نہیں ہو سکی: " + (error.localizedMessage ?: "unknown error")
                        }
                    }
                }
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                "main.command_executor_rejected",
                error
            )
            responseHudState = "error"
            launcherSurface?.setState("error", command)
            responseView.text = "کمانڈ شروع نہیں ہو سکی۔ دوبارہ کوشش کریں۔"
        }
    }

    /** Learns only explicit aliases that point to a command already supported offline. */
    private fun handleLearningCommand(raw: String): String? {
        val command = raw.trim()
        val normalized = command.lowercase(Locale.ROOT)
        val prefixes = listOf(
            "teach command:", "learn command:", "سیکھو:", "کمانڈ سکھاؤ:", "یہ کمانڈ یاد رکھو:"
        )
        val prefix = prefixes.firstOrNull { normalized.startsWith(it) }
        if (prefix != null) {
            val parts = command.drop(prefix.length).split("->", limit = 2)
            if (parts.size != 2) {
                return "اس طرح سکھائیں: teach command: youtube chalao -> youtube kholo"
            }
            val phrase = parts[0].trim()
            val supportedCommand = parts[1].trim()
            if (phrase.isBlank() || supportedCommand.isBlank()) {
                return "غلط بولے گئے جملے اور درست کمانڈ، دونوں بتائیں۔"
            }
            if (commandEngine.process(supportedCommand).action == com.idraak.quantum.core.CommandAction.None) {
                return "یہ درست کمانڈ ابھی آف لائن انجن میں موجود نہیں۔ پہلے کوئی چلنے والی کمانڈ دیں، مثلاً: youtube kholo"
            }
            return try {
                learnedCommandStore.remember(phrase, supportedCommand)
                "ٹھیک ہے، میں نے یہ جملہ اپنے آف لائن کمانڈ رولز میں محفوظ کر لیا۔ آئندہ “$phrase” کو “$supportedCommand” سمجھوں گا۔"
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "commands.learned_rule_save", error)
                "یہ کمانڈ محفوظ نہیں ہو سکی: " + (error.message ?: "storage error")
            }
        }

        if (normalized in listOf("show learned commands", "سیکھی ہوئی کمانڈز دکھاؤ", "میرے سیکھے ہوئے کمانڈ دکھاؤ")) {
            val learned = learnedCommandStore.all()
            return if (learned.isEmpty()) "ابھی کوئی نئی کمانڈ نہیں سکھائی گئی۔"
            else learned.entries.joinToString("\n") { "• “${it.key}” → “${it.value}”" }
        }

        val removePrefix = listOf("forget learned command:", "سیکھی کمانڈ بھول جاؤ:").firstOrNull {
            normalized.startsWith(it)
        }
        if (removePrefix != null) {
            val phrase = command.drop(removePrefix.length).trim()
            return if (learnedCommandStore.clear(phrase)) "یہ سیکھا ہوا کمانڈ رول ہٹا دیا۔"
            else "اس جملے کا کوئی محفوظ شدہ رول نہیں ملا۔"
        }
        return null
    }

    /**
     * Executes only explicit, single-step screen actions requested by the user.
     * It does not run hidden loops or tap unknown controls automatically.
     */
    private fun handleDirectAccessibilityCommand(raw: String): String? {
        val command = raw.trim()
        val lower = command.lowercase(Locale.ROOT)

        if (lower in listOf("read screen", "what is on screen", "screen text", "اسکرین پڑھو", "اسکرین پر کیا ہے", "اسکرین پر کیا لکھا ہے", "جو اسکرین پر ہے پڑھو")) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "اسکرین پڑھنے کے لیے Settings میں Idraak Accessibility فعال کریں۔"
            }
            val visibleText = IdraakAccessibilityService.readScreenText()
            return if (visibleText.isBlank()) "اسکرین پر پڑھنے کے قابل تحریر نہیں ملی۔"
            else "اسکرین پر نظر آنے والی تحریر یہ ہے:\\n$visibleText"
        }

        val longPressTarget = when {
            lower.matches(Regex("^(long press|press and hold)( on)? .+")) ->
                command.replaceFirst(Regex("^(long press|press and hold)( on)?\\s+"), "").trim()
            lower.matches(Regex("^.+(دبا کر پکڑو|دیر تک دباؤ)$")) ->
                command.replace(Regex("(دبا کر پکڑو|دیر تک دباؤ)$"), "").trim()
            else -> ""
        }
        if (longPressTarget.isNotBlank()) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "اسکرین کنٹرول کے لیے پہلے Settings میں جا کر Idraak Accessibility فعال کریں۔"
            }
            return if (IdraakAccessibilityService.longPressText(longPressTarget)) {
                "اسکرین پر '$longPressTarget' کو دیر تک دبانے کا ایکشن بھیج دیا۔"
            } else {
                "اسکرین پر '$longPressTarget' کے لیے long-press دستیاب نہیں ملا۔"
            }
        }

        val clickTarget = when {
            lower.matches(Regex("^(tap|click)( on)? .+")) ->
                command.replaceFirst(Regex("^(tap|click)( on)?\\s+"), "").trim()
            lower.matches(Regex("^.+(ٹیپ کرو|کلک کرو)$")) ->
                command.replace(Regex("(ٹیپ کرو|کلک کرو)$"), "")
                    .replace(Regex("^(اسکرین پر|screen)\\s*"), "")
                    .replace(Regex("\\s+کو$"), "").trim()
            else -> ""
        }
        if (clickTarget.isNotBlank()) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "اسکرین کنٹرول کے لیے پہلے Settings میں جا کر Idraak Accessibility کو فعال کریں۔"
            }
            return if (IdraakAccessibilityService.clickText(clickTarget)) {
                "اسکرین پر '$clickTarget' والا دستیاب بٹن ٹیپ کر دیا۔"
            } else {
                "اسکرین پر '$clickTarget' کے نام سے قابلِ رسائی بٹن نہیں ملا۔ ممکن ہے یہ چیز تصویر یا گیم کینوس میں ہو۔"
            }
        }

        if (lower in listOf("home", "go home", "ہوم پر جاؤ", "ہوم کھولو", "گھر واپس جاؤ")) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "Home کنٹرول کے لیے Settings میں Idraak Accessibility فعال کریں۔"
            }
            return if (IdraakAccessibilityService.goHome()) "Home screen کھولنے کا حکم دے دیا۔"
            else "Home screen ایکشن اس وقت دستیاب نہیں۔"
        }

        if (lower in listOf("show notifications", "open notifications", "نوٹیفکیشن دکھاؤ", "نوٹیفکیشن کھولو")) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "Notifications کنٹرول کے لیے Idraak Accessibility فعال کریں۔"
            }
            return if (IdraakAccessibilityService.showNotifications()) "Notifications panel کھول دیا۔"
            else "Notifications panel نہیں کھل سکا۔"
        }

        if (lower in listOf("quick settings", "open quick settings", "کھول فوری سیٹنگز", "فوری سیٹنگز کھولو", "کوئک سیٹنگز کھولو")) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "Quick Settings کے لیے Idraak Accessibility فعال کریں۔"
            }
            return if (IdraakAccessibilityService.showQuickSettings()) "Quick Settings panel کھول دیا۔"
            else "Quick Settings panel نہیں کھل سکا۔"
        }

        val isBack = lower in listOf("back", "go back", "واپس جاؤ", "پیچھے جاؤ", "واپس")
        if (isBack) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "Back کنٹرول کے لیے Idraak Accessibility فعال کریں۔"
            }
            return if (IdraakAccessibilityService.goBack()) "Back کر دیا۔"
            else "اس وقت Back ایکشن دستیاب نہیں۔"
        }

        val isScrollDown = lower in listOf("scroll down", "نیچے اسکرول کرو", "نیچے کرو", "swipe up", "اوپر سوائپ کرو")
        val isScrollUp = lower in listOf("scroll up", "اوپر اسکرول کرو", "اوپر کرو", "swipe down", "نیچے سوائپ کرو")
        if (isScrollDown || isScrollUp) {
            if (!IdraakAccessibilityService.isConnected()) {
                return "اسکرول کنٹرول کے لیے Idraak Accessibility فعال کریں۔"
            }
            val moved = if (isScrollDown) {
                IdraakAccessibilityService.scrollForward() || IdraakAccessibilityService.swipeUp()
            } else {
                IdraakAccessibilityService.scrollBackward() || IdraakAccessibilityService.swipeDown()
            }
            return if (moved) "اسکرین پر اسکرول/سوائپ ایکشن بھیج دیا۔"
            else "اس اسکرین پر اسکرول یا سوائپ ایکشن نہیں ہو سکا۔"
        }
        return null
    }

    private fun showConversationHistory() {
        val entries = historyStore.recent(100)
        val content = if (entries.isEmpty()) {
            "ابھی کوئی گفتگو محفوظ نہیں ہے۔"
        } else {
            entries.asReversed().joinToString("\n\n") { entry ->
                val speaker = if (entry.role == "user") "آپ" else "Idraak"
                "$speaker: ${entry.message}"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("CHAT HISTORY")
            .setMessage(content)
            .setPositiveButton("بند کریں", null)
            .show()
    }

    /**
     * Applies the current on-device Urdu voice choice and speech tuning.
     * Called after TTS initialization and whenever SettingsActivity returns.
     */
    private fun applySavedSpeechSettings() {
        val engine = speechOutput ?: return
        val voicePreferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val selectedVoiceName = voicePreferences.getString("voice_tts_name", null)
        val selectedVoice = engine.voices?.firstOrNull {
            it.name == selectedVoiceName && it.locale.language.equals("ur", ignoreCase = true)
        }

        val selectedVoiceResult = if (selectedVoice != null) {
            try { engine.setVoice(selectedVoice) } catch (_: Exception) { TextToSpeech.ERROR }
        } else {
            TextToSpeech.ERROR
        }
        val urduResult = if (selectedVoiceResult == TextToSpeech.SUCCESS) {
            TextToSpeech.SUCCESS
        } else {
            try { engine.setLanguage(Locale("ur", "PK")) }
            catch (_: Exception) { TextToSpeech.LANG_NOT_SUPPORTED }
        }
        // Never switch to English: spoken output is Urdu-only.
        val languageResult = urduResult

        try {
            engine.setSpeechRate(
                voicePreferences.getFloat("voice_speech_rate", 1.0f).coerceIn(0.7f, 1.3f)
            )
            engine.setPitch(
                voicePreferences.getFloat("voice_pitch", 1.0f).coerceIn(0.7f, 1.3f)
            )
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.foreground_tts_configuration", error)
        }
        speechOutputReady = languageResult >= TextToSpeech.SUCCESS
        if (!speechOutputReady) {
            IdraakDiagnostics.recordEvent(applicationContext, "expected_device_urdu_tts_unavailable")
        }
    }

    private fun speakUrdu(message: String) {
        if (speechOutputReady) {
            launcherSurface?.setState("speaking", message)
            val result = speechOutput?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "idraak-response")
            if (result == TextToSpeech.ERROR) {
                IdraakDiagnostics.recordEvent(applicationContext, "expected_device_tts_speak_rejected")
            }
        } else {
            launcherSurface?.setState(responseHudState, message)
        }
    }

    /** Memory changes happen only after an explicit remember/correct command. */
    private fun handleMemoryCommand(raw: String): String? {
        val command = raw.trim()
        val normalized = command.lowercase(Locale.ROOT)

        val rememberPrefix = listOf(
            "remember that ", "remember ", "یاد رکھو ", "یاد رکھنا ",
            "یہ یاد رکھو ", "یہ بات یاد رکھو ", "याद रखो ", "याद रखना "
        )
            .firstOrNull { normalized.startsWith(it) }
        if (rememberPrefix != null) {
            val fact = command.drop(rememberPrefix.length).trim()
            if (fact.isBlank()) return "Please tell me what you want me to remember."
            return try {
                val savedId = memoryStore.remember(fact)
                if (savedId > 0L) "Saved in this device's offline memory."
                else "I couldn't save that memory because local storage is unavailable."
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "memory.remember", error)
                "I couldn't save that memory: ${error.localizedMessage ?: "storage error"}"
            }
        }

        if (normalized in listOf(
                "what do you remember", "show memory", "list memories", "मेरी यादें बताओ",
                "تمہیں کیا یاد ہے", "کیا یاد ہے", "میری یادیں بتاؤ", "میری یادداشت دکھاؤ"
            )) {
            val memories = memoryStore.all()
            return if (memories.isEmpty()) "Your local memory is empty."
            else memories.joinToString(separator = "\n\n") { "• [${it.category}] ${it.content}" }
        }

        val searchPrefix = listOf("search memory for ", "find memory ", "یادداشت میں تلاش کرو ", "یادوں میں تلاش کرو ")
            .firstOrNull { normalized.startsWith(it) }
        if (searchPrefix != null) {
            val query = command.drop(searchPrefix.length).trim()
            if (query.isBlank()) return "Tell me what to search for."
            val matches = memoryStore.search(query)
            return if (matches.isEmpty()) "No matching memory found."
            else matches.joinToString(separator = "\n\n") { "• ${it.content}" }
        }

        val forgetPrefix = listOf(
            "forget memory ", "forget that ", "یہ بات بھول جاؤ ",
            "یادداشت سے حذف کرو ", "یہ یادداشت بھول جاؤ "
        )
            .firstOrNull { normalized.startsWith(it) }
        if (forgetPrefix != null) {
            val exactText = command.drop(forgetPrefix.length).trim()
            if (exactText.isBlank()) return "Tell me the exact memory you want removed."
            val deleted = memoryStore.forgetMatching(exactText)
            return if (deleted > 0) "Removed $deleted matching memory item(s) from this device."
            else "I couldn't find an exact matching memory to remove."
        }

        if (normalized.startsWith("correct memory:") || normalized.startsWith("یادداشت درست کرو:")) {
            val correction = command.substringAfter(":", "").split("->", limit = 2)
            if (correction.size != 2) return "Use this format: correct memory: old text -> corrected text"
            val changed = memoryStore.correct(correction[0], correction[1])
            return if (changed) "Memory corrected. The correction was added to the local history."
            else "Correction saved in history, but no exact existing memory matched the old text."
        }

        if (normalized == "show correction history" || normalized == "درستیوں کی تاریخ دکھاؤ") {
            val history = memoryStore.correctionHistory()
            return if (history.isEmpty()) "There are no saved corrections yet."
            else history.joinToString("\n\n") {
                "• ${it.previousValue} → ${it.correctedValue}"
            }
        }
        return null
    }

    override fun onPause() {
        // Manual capture belongs to the visible launcher Activity only. Stop it before
        // another screen/service can take the microphone; background listening is owned
        // independently by IdraakWakeWordService.
        voiceController?.destroy()
        voiceController = null
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // SettingsActivity may have changed the saved launcher theme while this
        // activity was paused. Force a redraw so HomeLauncherView picks it up.
        launcherSurface?.invalidate()
        // SettingsActivity may have changed the selected voice, speed, or pitch.
        // Re-apply them when the dashboard becomes active again.
        if (speechOutputReady) {
            applySavedSpeechSettings()
            greetIfPending()
        }
        if (shouldStartBackgroundVoice()) {
            startBackgroundVoice()
        }
        // Re-arm reminders that fired while notification permission was disabled.
        ReminderPermissionRecovery.restorePendingIfAllowed(this)
        if (!isLocked && ::responseView.isInitialized && voiceController == null) {
            // Keep the existing home view attached when returning from Settings.
            // Rebuilding it on every resume needlessly decodes the full-screen
            // artwork again and recreates all launcher shortcuts.
            voiceController = createVoiceController()
        }
    }

    override fun onDestroy() {
        geminiExecutor.shutdownNow()
        commandExecutor.shutdownNow()
        voiceController?.destroy()
        ownerVoiceVerifier.release()
        speechOutput?.stop()
        speechOutput?.shutdown()
        if (::responseView.isInitialized) {
            memoryStore.close()
            historyStore.close()
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
}
