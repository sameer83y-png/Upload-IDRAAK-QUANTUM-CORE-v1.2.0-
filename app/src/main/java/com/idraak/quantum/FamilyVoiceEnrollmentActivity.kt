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
    private lateinit var saveButton: Button
    private val samples = mutableListOf<FloatArray>()
    private var verifier: OwnerVoiceVerifier? = null
    private var modelReady = false
    @Volatile private var busy = false
    private var wasBackgroundVoiceEnabled = false
    private var backgroundRestarted = false
    private val memberId = UUID.randomUUID().toString()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wasBackgroundVoiceEnabled = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getBoolean("voice_background_enabled", false)
        stopService(Intent(this, IdraakWakeWordService::class.java))
        getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .edit().putBoolean("voice_background_enabled", false).apply()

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
            text = "Family member خود موجود ہو اور پہلے رضامندی دے۔ تین الگ نمونے ریکارڈ ہوں گے؛ اصل آڈیو محفوظ نہیں ہوگی، صرف encrypted voice profile فون میں رہے گی۔"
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
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMicrophoneIfNeeded()
            return
        }
        busy = true
        verifyOwnerButton.isEnabled = false
        status.text = "Owner کی شناخت چیک ہو رہی ہے…"
        worker.execute {
            val result = try {
                val active = verifier ?: OwnerVoiceVerifier(this).also { verifier = it }
                active.verifyDetailed(OwnerVoiceVerifier.captureVerificationSample(this))
            } catch (error: Exception) {
                com.idraak.quantum.IdraakDiagnostics.recordNonFatal(applicationContext, "family_enrollment.owner_confirmation", error)
                OwnerVoiceVerificationResult.UNAVAILABLE
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                verifyOwnerButton.isEnabled = true
                if (result == OwnerVoiceVerificationResult.MATCH) {
                    ownerAuthorized = true
                    recordButton.isEnabled = true
                    status.text = "Owner تصدیق ہو گیا۔ اب Family Member کی رضامندی لے کر اس کے نمونے ریکارڈ کریں۔"
                } else {
                    recordButton.isEnabled = false
                    status.text = when (result) {
                        OwnerVoiceVerificationResult.MISMATCH -> "Owner کی آواز میچ نہیں ہوئی۔ Family enrollment بند ہے۔"
                        OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO -> "Owner کی آواز واضح نہیں تھی۔ دوبارہ کوشش کریں۔"
                        OwnerVoiceVerificationResult.UNAVAILABLE -> "Owner verification دستیاب نہیں۔ Family enrollment نہیں ہو سکتا۔"
                        OwnerVoiceVerificationResult.MATCH -> "Owner تصدیق ہو گیا۔"
                    }
                }
            }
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
        if (busy || !ownerAuthorized || !consent.isChecked || samples.size != OwnerVoiceVerifier.REQUIRED_ENROLLMENT_SAMPLES) return
        // Read Android views on the main thread. The worker must receive immutable
        // values rather than touching EditText from a background thread.
        val displayName = nameInput.text.toString().trim()
        val relationship = relationInput.text.toString().trim()
        if (displayName.isBlank() || relationship.isBlank()) {
            status.text = "Family member کا نام اور رشتہ درج کریں۔"
            return
        }
        val enrollmentSamples = samples.toList()
        busy = true
        recordButton.isEnabled = false
        saveButton.isEnabled = false
        verifyOwnerButton.isEnabled = false
        status.text = "Family profile محفوظ کرنے سے پہلے Owner کی آواز دوبارہ چیک ہوگی۔"
        worker.execute {
            try {
                val active = verifier ?: OwnerVoiceVerifier(this).also { verifier = it }
                val ownerCheck = try {
                    active.verifyDetailed(
                        OwnerVoiceVerifier.captureVerificationSample(applicationContext)
                    )
                } catch (error: Exception) {
                    com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                        applicationContext, "family_enrollment.final_owner_check", error
                    )
                    OwnerVoiceVerificationResult.UNAVAILABLE
                }
                if (ownerCheck != OwnerVoiceVerificationResult.MATCH) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        ownerAuthorized = false
                        busy = false
                        recordButton.isEnabled = false
                        saveButton.isEnabled = true
                        verifyOwnerButton.isEnabled = true
                        status.text = when (ownerCheck) {
                            OwnerVoiceVerificationResult.MISMATCH ->
                                "Family profile محفوظ کرنے سے پہلے Owner کی دوبارہ تصدیق ضروری ہے۔ آواز میچ نہیں ہوئی۔"
                            OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO ->
                                "Owner کی آواز واضح نہیں ملی۔ دوبارہ تصدیق کریں۔"
                            OwnerVoiceVerificationResult.UNAVAILABLE ->
                                "Owner verification دستیاب نہیں۔ Family profile محفوظ نہیں کیا گیا۔"
                            OwnerVoiceVerificationResult.MATCH -> "Owner تصدیق ہو گیا۔"
                        }
                    }
                    return@execute
                }
                active.enrollFamilyMember(
                    memberId,
                    displayName,
                    relationship,
                    enrollmentSamples
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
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
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", true).apply()
            ContextCompat.startForegroundService(
                this,
                Intent(this, IdraakWakeWordService::class.java).setAction(IdraakWakeWordService.ACTION_START)
            )
            backgroundRestarted = true
        } catch (error: Exception) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).apply()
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
    }
}
