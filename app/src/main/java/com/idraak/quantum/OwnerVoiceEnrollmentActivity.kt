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
        stopService(Intent(this, IdraakWakeWordService::class.java))
        getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .edit().putBoolean("voice_background_enabled", false).apply()

        if (com.idraak.quantum.core.OwnerVoiceProfileStore(this).hasProfile() ||
            com.idraak.quantum.core.AppLockManager(this).isEnabled()
        ) {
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
                    }
                )
            )
        } else {
            ownerAuthorized = true
            renderEnrollmentScreen()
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
        } else {
            setContentView(
                AppLockGateView(
                    this,
                    "VERIFY OWNER BEFORE VOICE UPDATE",
                    onUnlocked = {
                        ownerAuthorized = true
                        renderEnrollmentScreen()
                    },
                    onDeviceCredentialRequested = { intent ->
                        startActivityForResult(intent, AppLockGateView.REQUEST_DEVICE_CREDENTIAL)
                    }
                )
            )
        }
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
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", true).apply()
            ContextCompat.startForegroundService(
                this,
                Intent(this, IdraakWakeWordService::class.java)
                    .setAction(IdraakWakeWordService.ACTION_START)
            )
            backgroundRestarted = true
        } catch (error: Exception) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).apply()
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
