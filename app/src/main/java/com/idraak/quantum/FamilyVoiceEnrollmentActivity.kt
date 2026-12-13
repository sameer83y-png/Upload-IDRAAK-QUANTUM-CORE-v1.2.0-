package com.idraak.quantum

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.idraak.quantum.core.IdraakWakeWordService
import com.idraak.quantum.core.OwnerVoiceVerifier
import com.idraak.quantum.core.OwnerVoiceVerificationResult
import java.util.UUID
import java.util.concurrent.Executors

/** Family enrollment is explicit: the speaker must agree before any sample is captured. */
class FamilyVoiceEnrollmentActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var nameInput: EditText
    private lateinit var relationInput: EditText
    private lateinit var consent: CheckBox
    private lateinit var status: TextView
    private lateinit var recordButton: Button
    private lateinit var verifyOwnerButton: Button
    private var ownerAuthorized = false
    private var deviceCredentialInProgress = false
    private var pendingSaveAfterCredential = false
    private var pendingEnrollment: PendingFamilyEnrollment? = null
    private lateinit var saveButton: Button
    private val samples = mutableListOf<FloatArray>()
    private var verifier: OwnerVoiceVerifier? = null
    private var modelReady = false
    @Volatile private var busy = false
    private var wasBackgroundVoiceEnabled = false
    private var backgroundRestarted = false
    private val memberId = UUID.randomUUID().toString()

    private data class PendingFamilyEnrollment(
        val displayName: String,
        val relationship: String,
        val samples: List<FloatArray>
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wasBackgroundVoiceEnabled = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getBoolean("voice_background_enabled", false)
        check(
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
        ) { "Could not durably pause background voice for family enrollment." }
        stopService(Intent(this, IdraakWakeWordService::class.java))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 30, 28, 28)
            setBackgroundColor(Color.rgb(5, 10, 23))
        }
        root.addView(TextView(this).apply {
            text = "ADD FAMILY VOICE"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(67, 218, 255))
        }, match())
        root.addView(TextView(this).apply {
            text = "Family member خود موجود ہو اور پہلے رضامندی دے۔ تین الگ نمونے ریکارڈ ہوں گے؛ اصل آڈیو محفوظ نہیں ہوگی، صرف encrypted voice profile فون میں رہے گی۔ ابتدا میں صرف عام گفتگو کی اجازت ہوگی؛ Apps، Calls، Alarms اور Volume کی اجازت Owner بعد میں Settings سے دے گا۔"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 18, 0, 18)
        }, match())
        nameInput = EditText(this).apply {
            hint = "Family member name"
            setSingleLine(true)
        }
        root.addView(nameInput, match())
        relationInput = EditText(this).apply {
            hint = "Relationship (Mother, Sister, etc.)"
            setSingleLine(true)
        }
        root.addView(relationInput, match())
        consent = CheckBox(this).apply {
            text = "This person understands and agrees to voice enrollment."
            setTextColor(Color.WHITE)
        }
        root.addView(consent, match())
        status = TextView(this).apply {
            text = "Samples: 0 / 3"
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(0, 14, 0, 14)
        }
        root.addView(status, match())
        verifyOwnerButton = Button(this).apply {
            text = "VERIFY OWNER BEFORE ENROLLMENT"
            setOnClickListener { verifyOwner() }
        }
        root.addView(verifyOwnerButton, match())
        recordButton = Button(this).apply {
            text = "PREPARE VOICE MODEL"
            isEnabled = false
            setOnClickListener { recordNextSample() }
        }
        root.addView(recordButton, match())
        saveButton = Button(this).apply {
            text = "SAVE FAMILY VOICE"
            isEnabled = false
            setOnClickListener { saveProfile() }
        }
        root.addView(saveButton, match())
        root.addView(Button(this).apply {
            text = "CANCEL"
            setOnClickListener { finish() }
        }, match())
        setContentView(root)
        requestMicrophoneIfNeeded()
    }

    private fun requestMicrophoneIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
        }
    }

    private fun verifyOwner() {
        if (busy) return
        requestOwnerDeviceCredential(forSave = false)
    }

    private fun requestOwnerDeviceCredential(forSave: Boolean) {
        if (busy) return
        if (!com.idraak.quantum.core.AppLockManager(this).hasDeviceCredentialFallback()) {
            ownerAuthorized = false
            recordButton.isEnabled = false
            if (forSave) {
                pendingSaveAfterCredential = false
                pendingEnrollment = null
            }
            status.text = "Family enrollment کے لیے پہلے Android Settings میں فون کا PIN، Pattern یا Password بنائیں۔"
            try {
                startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
            } catch (error: Exception) {
                com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                    applicationContext, "family_enrollment.open_security_settings", error
                )
            }
            return
        }
        val keyguard = getSystemService(android.content.Context.KEYGUARD_SERVICE)
            as? android.app.KeyguardManager
        val credentialIntent = keyguard?.createConfirmDeviceCredentialIntent(
            "Verify Owner for Family enrollment",
            "Confirm the phone owner's PIN, pattern, or password"
        )
        if (credentialIntent == null) {
            status.text = "فون کا محفوظ PIN، Pattern یا Password تصدیق صفحہ دستیاب نہیں۔"
            return
        }
        pendingSaveAfterCredential = forSave
        busy = true
        verifyOwnerButton.isEnabled = false
        recordButton.isEnabled = false
        saveButton.isEnabled = false
        status.text = if (forSave) {
            "Family profile محفوظ کرنے سے پہلے فون کے محفوظ PIN، Pattern یا Password سے دوبارہ تصدیق کریں۔"
        } else {
            "Owner کی شناخت کے لیے فون کا محفوظ PIN، Pattern یا Password تصدیق کریں۔"
        }
        deviceCredentialInProgress = true
        try {
            startActivityForResult(credentialIntent, REQUEST_OWNER_CREDENTIAL)
        } catch (error: Exception) {
            deviceCredentialInProgress = false
            busy = false
            pendingSaveAfterCredential = false
            verifyOwnerButton.isEnabled = true
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                applicationContext, "family_enrollment.device_credential", error
            )
            status.text = "فون کا محفوظ PIN، Pattern یا Password تصدیق صفحہ نہیں کھل سکا۔"
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_OWNER_CREDENTIAL) return
        deviceCredentialInProgress = false
        busy = false
        verifyOwnerButton.isEnabled = true
        if (resultCode != RESULT_OK) {
            ownerAuthorized = false
            pendingSaveAfterCredential = false
            pendingEnrollment = null
            recordButton.isEnabled = false
            saveButton.isEnabled = false
            status.text = "Device credential تصدیق مکمل نہیں ہوئی۔ Family enrollment بند ہے۔"
            return
        }
        ownerAuthorized = true
        recordButton.isEnabled = samples.size < OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
        status.text = "Owner device credential سے تصدیق ہو گیا۔ Family Member کی واضح رضامندی کے بعد نمونے ریکارڈ کریں۔"
        if (pendingSaveAfterCredential) {
            val pending = pendingEnrollment
            pendingSaveAfterCredential = false
            pendingEnrollment = null
            if (pending != null) persistFamilyProfile(pending)
        }
    }

    private fun recordNextSample() {
        if (!ownerAuthorized) {
            status.text = "Family profile بنانے سے پہلے Owner کی تصدیق ضروری ہے۔"
            return
        }
        if (busy || samples.size >= OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES) return
        if (!consent.isChecked || nameInput.text.toString().trim().isBlank() ||
            relationInput.text.toString().trim().isBlank()
        ) {
            status.text = "پہلے نام، رشتہ اور اس شخص کی واضح رضامندی درج کریں۔"
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMicrophoneIfNeeded()
            return
        }
        busy = true
        recordButton.isEnabled = false
        saveButton.isEnabled = false
        if (!modelReady) {
            status.text = "Offline speaker model تیار ہو رہا ہے۔"
            worker.execute {
                try {
                    val active = verifier ?: OwnerVoiceVerifier(this).also { verifier = it }
                    active.prepare()
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        modelReady = true
                        busy = false
                        recordButton.text = "RECORD SAMPLE 1 / 3"
                        recordButton.isEnabled = true
                        status.text = "اب یہ Family Member چار سیکنڈ مسلسل بولے۔"
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        busy = false
                        recordButton.isEnabled = true
                        status.text = error.message ?: "Voice model تیار نہیں ہوا۔"
                    }
                }
            }
            return
        }
        status.text = "چار سیکنڈ بولیں…"
        worker.execute {
            try {
                samples.add(OwnerVoiceVerifier.captureEnrollmentSample(this))
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    status.text = "Sample ${samples.size} / 3 ریکارڈ ہوا۔"
                    recordButton.text = "RECORD SAMPLE ${samples.size + 1} / 3"
                    recordButton.isEnabled = samples.size < OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
                    saveButton.isEnabled = samples.size == OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    recordButton.isEnabled = true
                    status.text = error.message ?: "Voice sample ریکارڈ نہیں ہوا۔"
                }
            }
        }
    }

    private fun saveProfile() {
        if (busy || !ownerAuthorized || !consent.isChecked ||
            samples.size != OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
        ) return
        val displayName = nameInput.text.toString().trim()
        val relationship = relationInput.text.toString().trim()
        if (displayName.isBlank() || relationship.isBlank()) {
            status.text = "Family member کا نام اور رشتہ درج کریں۔"
            return
        }
        pendingEnrollment = PendingFamilyEnrollment(
            displayName,
            relationship,
            samples.map { it.copyOf() }
        )
        // A voice recording can be replayed. Reconfirm with Android immediately before
        // changing the encrypted family profile.
        requestOwnerDeviceCredential(forSave = true)
    }

    private fun persistFamilyProfile(pending: PendingFamilyEnrollment) {
        busy = true
        recordButton.isEnabled = false
        saveButton.isEnabled = false
        verifyOwnerButton.isEnabled = false
        status.text = "Family profile encrypted storage میں محفوظ ہو رہا ہے…"
        worker.execute {
            try {
                val active = verifier ?: OwnerVoiceVerifier(this).also { verifier = it }
                active.enrollFamilyMember(
                    memberId,
                    pending.displayName,
                    pending.relationship,
                    pending.samples
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    status.text = "Family voice profile محفوظ ہو گیا۔"
                    if (wasBackgroundVoiceEnabled) restartBackgroundVoice()
                    recordButton.postDelayed({ finish() }, 1200)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    busy = false
                    recordButton.isEnabled = samples.size < OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES
                    saveButton.isEnabled = true
                    verifyOwnerButton.isEnabled = true
                    status.text = error.message ?: "Family profile محفوظ نہیں ہو سکا۔"
                }
            }
        }
    }

    private fun restartBackgroundVoice() {
        try {
            check(
                getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    .edit().putBoolean("voice_background_enabled", true).commit()
            ) { "Could not durably restore background voice after family enrollment." }
            ContextCompat.startForegroundService(
                this,
                Intent(this, IdraakWakeWordService::class.java).setAction(IdraakWakeWordService.ACTION_START)
            )
            backgroundRestarted = true
        } catch (error: Exception) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                applicationContext, "family_enrollment.background_voice_resume", error
            )
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE) {
            status.text = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                "Microphone permission مل گئی۔"
            } else {
                "Microphone permission ضروری ہے۔ فون کی App Info میں اجازت فعال کریں۔"
            }
            // Keep both controls retryable after denial. Their handlers re-check
            // permission and request it again instead of trapping the user on this screen.
            recordButton.isEnabled = ownerAuthorized && !busy
            verifyOwnerButton.isEnabled = !busy
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        verifier?.let { active -> Thread({ active.release() }, "idraak-family-enrollment-release").start() }
        verifier = null
        if (wasBackgroundVoiceEnabled && !backgroundRestarted &&
            com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile()
        ) restartBackgroundVoice()
        super.onDestroy()
    }

    private fun match() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    companion object {
        private const val REQUEST_MICROPHONE = 4212
        private const val REQUEST_OWNER_CREDENTIAL = 4213
    }
}
