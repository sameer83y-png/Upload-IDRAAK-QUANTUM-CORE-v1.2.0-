package com.idraak.quantum

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.idraak.quantum.core.IdraakWakeWordService
import com.idraak.quantum.core.OwnerVoiceVerifier
import java.util.concurrent.Executors

class OwnerVoiceEnrollmentActivity : androidx.fragment.app.FragmentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var recordButton: Button
    private lateinit var saveButton: Button
    private val samples = mutableListOf<FloatArray>()
    private var verifier: OwnerVoiceVerifier? = null
    private var wasBackgroundVoiceEnabled = false
    private var backgroundRestarted = false
    private var modelReady = false
    private var ownerAuthorized = false
    private var deviceCredentialInProgress = false
    @Volatile private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wasBackgroundVoiceEnabled = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getBoolean("voice_background_enabled", false)
        check(
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
        ) { "Could not durably pause background voice for owner enrollment." }
        stopService(Intent(this, IdraakWakeWordService::class.java))

        if (com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile() ||
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            showExistingOwnerGate()
        } else {
            // First enrollment has no voice profile to authenticate against. Require
            // Android's existing device credential so another person holding an
            // unlocked app screen cannot silently claim the Owner identity.
            showInitialOwnerEnrollmentGate()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != AppLockGateView.REQUEST_DEVICE_CREDENTIAL) return
        deviceCredentialInProgress = false
        if (resultCode == RESULT_OK) {
            ownerAuthorized = true
            renderEnrollmentScreen()
        } else if (com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile() ||
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
            showExistingOwnerGate()
        } else {
            showInitialOwnerEnrollmentGate()
        }
    }

    private fun showExistingOwnerGate() {
        setContentView(
            AppLockGateView(
                this,
                "VERIFY OWNER BEFORE VOICE UPDATE",
                onUnlocked = {
                    ownerAuthorized = true
                    renderEnrollmentScreen()
                },
                onDeviceCredentialRequested = { intent ->
                    deviceCredentialInProgress = true
                    try {
                        startActivityForResult(intent, AppLockGateView.REQUEST_DEVICE_CREDENTIAL)
                    } catch (error: Exception) {
                        deviceCredentialInProgress = false
                        throw error
                    }
                },
                requireDeviceAuthentication = true
            )
        )
    }

    private fun showInitialOwnerEnrollmentGate() {
        ownerAuthorized = false
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 32, 28, 32)
            setBackgroundColor(Color.rgb(5, 10, 23))
        }
        root.addView(TextView(this).apply {
            text = "VERIFY PHONE OWNER"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(67, 218, 255))
        }, match())
        val secureLockAvailable =
            com.idraak.quantum.core.AppLockManager(this).hasDeviceCredentialFallback()
        val status = TextView(this).apply {
            text = if (secureLockAvailable) {
                "پہلی Owner Voice enrollment سے پہلے فون کا PIN، Pattern یا Password verify کریں۔"
            } else {
                "پہلی Owner Voice enrollment محفوظ رکھنے کے لیے پہلے Android Settings میں فون کا PIN، Pattern یا Password بنائیں۔"
            }
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 20, 0, 20)
        }
        root.addView(status, match())
        root.addView(Button(this).apply {
            text = if (secureLockAvailable) "VERIFY WITH PHONE PIN / PATTERN" else "OPEN ANDROID SECURITY SETTINGS"
            setOnClickListener {
                val keyguard = getSystemService(android.content.Context.KEYGUARD_SERVICE)
                    as? android.app.KeyguardManager
                val credentialIntent = keyguard?.createConfirmDeviceCredentialIntent(
                    "Verify first Owner enrollment",
                    "Confirm the phone owner's PIN, pattern, or password"
                )
                if (credentialIntent == null) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
                    } catch (error: Exception) {
                        com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                            applicationContext, "owner_enrollment.open_security_settings", error
                        )
                        status.text = "Android Security Settings نہیں کھل سکیں۔ فون کی Settings میں Screen Lock فعال کریں۔"
                    }
                    return@setOnClickListener
                }
                deviceCredentialInProgress = true
                try {
                    startActivityForResult(credentialIntent, AppLockGateView.REQUEST_DEVICE_CREDENTIAL)
                } catch (error: Exception) {
                    deviceCredentialInProgress = false
                    com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                        applicationContext, "owner_enrollment.device_credential", error
                    )
                    status.text = "فون کا محفوظ PIN، Pattern یا Password verify نہیں ہو سکا۔"
                }
            }
        }, match().apply { topMargin = 12 })
        root.addView(Button(this).apply {
            text = "CANCEL"
            setOnClickListener { finish() }
        }, match().apply { topMargin = 10 })
        setContentView(root)
    }

    private fun renderEnrollmentScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 36, 28, 28)
            setBackgroundColor(Color.rgb(5, 10, 23))
        }
        root.addView(TextView(this).apply {
            text = "IDRAAK OWNER VOICE SETUP"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(67, 218, 255))
        }, match())
        root.addView(TextView(this).apply {
            text = "اپنی آواز کے تین الگ نمونے ریکارڈ کریں۔ یہ نمونے فون پر محفوظ ہوں گے؛ اصل آڈیو محفوظ نہیں ہوگی۔ ہر نمونے میں عام انداز میں مسلسل بولیں۔"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 22, 0, 22)
        }, match())
        status = TextView(this).apply {
            text = "نمونہ 0 / 3"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(0, 12, 0, 16)
        }
        root.addView(status, match())
        recordButton = Button(this).apply {
            text = "RECORD VOICE SAMPLE"
            setOnClickListener { recordNextSample() }
        }
        root.addView(recordButton, match())
        saveButton = Button(this).apply {
            text = "SAVE OWNER VOICE PROFILE"
            isEnabled = false
            setOnClickListener { saveProfile() }
        }
        root.addView(saveButton, match())
        root.addView(Button(this).apply {
            text = "CANCEL"
            setOnClickListener { finish() }
        }, match())
        setContentView(root)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_MICROPHONE
            )
            recordButton.isEnabled = false
        }
    }

    private fun recordNextSample() {
        if (!ownerAuthorized) {
            status.text = "Voice profile update سے پہلے Owner کی تصدیق ضروری ہے۔"
            return
        }
        if (busy || samples.size >= OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_MICROPHONE
            )
            return
        }

        busy = true
        recordButton.isEnabled = false
        saveButton.isEnabled = false
        if (!modelReady) {
            status.text = "آف لائن speaker model پہلی بار تیار ہو رہا ہے۔ مکمل ہونے پر ریکارڈ بٹن دوبارہ دبائیں۔"
            worker.execute {
                try {
                    val active = verifier ?: OwnerVoiceVerifier(this).also { verifier = it }
                    active.prepare()
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        modelReady = true
                        status.text = "Model تیار ہے۔ اب ریکارڈ بٹن دبائیں اور چار سیکنڈ مسلسل بولیں۔"
                        recordButton.text = "RECORD SAMPLE 1 / 3"
                        recordButton.isEnabled = true
                        busy = false
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        status.text = error.message ?: "Speaker model تیار نہیں ہو سکا۔"
                        recordButton.isEnabled = true
                        busy = false
                    }
                }
            }
            return
        }

        status.text = "چار سیکنڈ بولیں…"
        worker.execute {
            try {
                val active = verifier ?: throw IllegalStateException("Speaker model is not ready.")
                val audio = OwnerVoiceVerifier.captureEnrollmentSample(this)
                samples.add(audio)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = "نمونہ " + samples.size + " / 3 محفوظ ہوا۔"
                    recordButton.text = "RECORD SAMPLE " + (samples.size + 1) + " / 3"
                    recordButton.isEnabled = samples.size < OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
                    saveButton.isEnabled = samples.size == OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
                    busy = false
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = error.message ?: "Voice sample ریکارڈ نہیں ہو سکا۔"
                    recordButton.isEnabled = true
                    busy = false
                }
            }
        }
    }

    private fun saveProfile() {
        if (!ownerAuthorized || busy || samples.size != OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES) return
        busy = true
        recordButton.isEnabled = false
        saveButton.isEnabled = false
        status.text = "آپ کی آواز کا encrypted profile بنایا جا رہا ہے…"
        worker.execute {
            try {
                val active = verifier ?: OwnerVoiceVerifier(this).also { verifier = it }
                active.enroll(samples.toList())
                getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    .edit().putBoolean("owner_voice_enrolled", true).apply()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = "Owner voice profile محفوظ ہو گیا۔"
                    recordButton.isEnabled = false
                    saveButton.isEnabled = false
                    if (wasBackgroundVoiceEnabled) restartBackgroundVoice()
                    recordButton.postDelayed({ finish() }, 1200)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = error.message ?: "Owner voice profile محفوظ نہیں ہو سکا۔"
                    recordButton.isEnabled = true
                    saveButton.isEnabled = true
                    busy = false
                }
            }
        }
    }

    private fun restartBackgroundVoice() {
        try {
            check(
                getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    .edit().putBoolean("voice_background_enabled", true).commit()
            ) { "Could not durably restore background voice after owner enrollment." }
            ContextCompat.startForegroundService(
                this,
                Intent(this, IdraakWakeWordService::class.java)
                    .setAction(IdraakWakeWordService.ACTION_START)
            )
            backgroundRestarted = true
        } catch (error: Exception) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                applicationContext, "owner_enrollment.background_voice_resume", error
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            // Keep the button available after denial so the user can retry the
            // Android permission request instead of being trapped on this screen.
            recordButton.isEnabled = !busy &&
                samples.size < OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
            if (granted) {
                status.text = "Microphone permission مل گئی۔ اب ریکارڈ بٹن دبائیں۔"
            } else {
                status.text = "Microphone permission ضروری ہے۔ دوبارہ کوشش کریں؛ اگر اجازت کا پیغام نہ آئے تو فون کی App Info میں Microphone اجازت آن کریں۔"
            }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        verifier?.let { active ->
            Thread({ active.release() }, "idraak-enrollment-model-release").start()
        }
        verifier = null
        if (wasBackgroundVoiceEnabled && !backgroundRestarted &&
            com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile()
        ) {
            restartBackgroundVoice()
        }
        super.onDestroy()
    }

    private fun match() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    companion object {
        private const val REQUEST_MICROPHONE = 4211
    }
}
