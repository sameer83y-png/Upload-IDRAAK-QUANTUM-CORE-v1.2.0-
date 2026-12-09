package com.idraak.quantum

import androidx.fragment.app.FragmentActivity
import android.widget.EditText
import android.text.InputType
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import com.idraak.quantum.core.OfflineUrduNeuralTts
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicit, user-triggered download and preview for the generic offline Urdu neural voice.
 * This is not a clone of the device owner's voice.
 */
class OfflineUrduNeuralVoiceActivity : FragmentActivity() {
    private var screenAuthorized = false
    private var reauthenticationRequired = false
    private val worker = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var activeEngine: OfflineUrduNeuralTts? = null
    private lateinit var status: TextView
    private lateinit var startButton: Button
    private lateinit var useVoiceButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screenAuthorized = !com.idraak.quantum.core.AppLockManager(this).isEnabled()
        if (screenAuthorized) renderVoiceScreen() else showUnlockScreen()
    }

    override fun onResume() {
        super.onResume()
        if (reauthenticationRequired && com.idraak.quantum.core.AppLockManager(this).isEnabled()) {
            reauthenticationRequired = false
            screenAuthorized = false
            showUnlockScreen()
        }
    }

    override fun onStop() {
        if (screenAuthorized && !isFinishing && com.idraak.quantum.core.AppLockManager(this).isEnabled()) {
            reauthenticationRequired = true
            screenAuthorized = false
        }
        super.onStop()
    }

    private fun showUnlockScreen() {
        screenAuthorized = false
        val manager = com.idraak.quantum.core.AppLockManager(this)
        if (!manager.isEnabled()) {
            screenAuthorized = true
            renderVoiceScreen()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            setBackgroundColor(getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getInt("background", 0xFF050A17.toInt()))
        }
        root.addView(TextView(this).apply {
            text = "PRIVATE VOICE SETTINGS"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(0xFF43DAFF.toInt())
        }, match())
        root.addView(TextView(this).apply {
            text = "آف لائن آواز کی نجی سیٹنگز کے لیے اپنا ایپ پاس ورڈ درج کریں"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(0), dp(14), dp(0), dp(18))
        }, match())
        val password = EditText(this).apply {
            hint = "App password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF888888.toInt())
        }
        root.addView(password, match())
        val status = TextView(this).apply {
            setTextColor(0xFFFF8282.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(10), dp(0), dp(4))
        }
        root.addView(status, match())
        root.addView(Button(this).apply {
            text = "UNLOCK"
            setOnClickListener {
                val entered = password.text.toString().toCharArray()
                val valid = try { manager.verify(entered) }
                finally { entered.fill(0.toChar()) }
                if (valid) {
                    screenAuthorized = true
                    renderVoiceScreen()
                } else {
                    password.text.clear()
                    status.text = "پاس ورڈ درست نہیں۔ دوبارہ کوشش کریں۔"
                }
            }
        }, match().apply { topMargin = dp(12) })
        root.addView(Button(this).apply {
            text = "BACK"
            setOnClickListener { finish() }
        }, match().apply { topMargin = dp(10) })
        setScrollableContent(root)
    }

    private fun renderVoiceScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(36), dp(24), dp(24))
            setBackgroundColor(getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getInt("background", 0xFF050A17.toInt()))
        }
        root.addView(TextView(this).apply {
            text = "OFFLINE URDU NEURAL VOICE"
            textSize = 21f
            gravity = Gravity.CENTER
            setTextColor(0xFF43DAFF.toInt())
            setPadding(dp(0), dp(0), dp(0), dp(18))
        }, match())
        root.addView(TextView(this).apply {
            text = "This optional model downloads about 21 MB once, then generates Urdu speech on this device without an online voice API. It is a generic Urdu voice, not your personal voice."
            textSize = 14f
            setTextColor(0xFFE0E7F0.toInt())
            setPadding(dp(0), dp(0), dp(0), dp(20))
        }, match())
        status = TextView(this).apply {
            text = "Model has not been downloaded by this screen yet. Tap below when you are ready."
            textSize = 13f
            setTextColor(0xFFB8C7D9.toInt())
            setPadding(dp(0), dp(8), dp(0), dp(18))
        }
        root.addView(status, match())
        startButton = Button(this).apply {
            text = "DOWNLOAD MODEL & TEST URDU VOICE"
            setOnClickListener { downloadAndPreview() }
        }
        root.addView(startButton, match())
        useVoiceButton = Button(this).apply {
            text = "USE NEURAL VOICE FOR IDRAAK REPLIES"
            isEnabled = OfflineUrduNeuralTts(applicationContext).isModelReady()
            setOnClickListener {
                if (saveVoicePreference(true)) {
                    status.text = "Offline Urdu neural voice selected for Idraak replies. Android TTS remains the fallback."
                    useVoiceButton.isEnabled = false
                } else {
                    status.text = "Could not save the voice choice. See Diagnostics."
                }
            }
        }
        root.addView(useVoiceButton, match().apply { topMargin = dp(10) })
        root.addView(Button(this).apply {
            text = "USE DEVICE URDU VOICE INSTEAD"
            setOnClickListener {
                if (saveVoicePreference(false)) {
                    status.text = "Device Urdu voice selected for Idraak replies."
                    useVoiceButton.isEnabled = true
                } else {
                    status.text = "Could not save the voice choice. See Diagnostics."
                }
            }
        }, match().apply { topMargin = dp(6) })
        root.addView(Button(this).apply {
            text = "BACK TO SETTINGS"
            setOnClickListener { finish() }
        }, match().apply { topMargin = dp(12) })
        setScrollableContent(root)
    }

    private fun setScrollableContent(content: LinearLayout) {
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        })
    }

    private fun downloadAndPreview() {
        if (!startButton.isEnabled) return
        startButton.isEnabled = false
        status.text = "Preparing the offline Urdu voice model…"
        worker.execute {
            val engine = OfflineUrduNeuralTts(applicationContext)
            activeEngine = engine
            try {
                engine.prepare { percent ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            status.text = "Downloading Urdu voice model: $percent%"
                        }
                    }
                }
                if (cancelled.get()) return@execute
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) status.text = "Model ready. Generating Urdu preview…"
                }
                val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
                val audio = engine.generate(
                    "السلام علیکم، میں ادراک ہوں۔ یہ آف لائن اردو نیورل آواز کا نمونہ ہے۔",
                    preferences.getFloat("voice_speech_rate", 1.0f)
                )
                if (cancelled.get()) return@execute
                playAudio(audio)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        status.text = "Preview finished. Tap USE NEURAL VOICE FOR IDRAAK REPLIES to select it."
                        startButton.isEnabled = true
                        useVoiceButton.isEnabled = true
                    }
                }
            } catch (error: Exception) {
                if (error !is java.util.concurrent.CancellationException && !cancelled.get()) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "voice.neural_setup_or_preview",
                        error
                    )
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            status.text = "Voice setup failed: " + (error.localizedMessage ?: "unknown error")
                            startButton.isEnabled = true
                            // Keep model selection available if download succeeded but preview playback failed.
                            useVoiceButton.isEnabled = engine.isModelReady()
                        }
                    }
                }
            } finally {
                engine.release()
                if (activeEngine === engine) activeEngine = null
            }
        }
    }

    private fun playAudio(audio: OfflineUrduNeuralTts.FloatAudio) {
        val minimum = AudioTrack.getMinBufferSize(
            audio.sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minimum > 0) { "Audio output is unavailable on this device." }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(audio.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimum, minOf(audio.samples.size * 4, audio.sampleRate * 4)))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack = track
        try {
            track.play()
            var offset = 0
            while (offset < audio.samples.size && !cancelled.get()) {
                val written = track.write(
                    audio.samples,
                    offset,
                    audio.samples.size - offset,
                    AudioTrack.WRITE_BLOCKING
                )
                check(written > 0) { "Audio playback stopped unexpectedly." }
                offset += written
            }
            while (!cancelled.get() && track.playbackHeadPosition < audio.samples.size) {
                Thread.sleep(20)
            }
        } finally {
            try { track.stop() } catch (_: Exception) { }
            track.release()
            audioTrack = null
        }
    }

    override fun onDestroy() {
        cancelled.set(true)
        activeEngine?.cancelPreparation()
        try { audioTrack?.stop() } catch (_: Exception) { }
        audioTrack = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun saveVoicePreference(enabled: Boolean): Boolean {
        return try {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_use_neural", enabled).apply()
            true
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                applicationContext,
                "voice.neural_preference_save",
                error
            )
            false
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun match() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )
}
