package com.idraak.quantum.core

import com.idraak.quantum.IdraakDiagnostics
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fully local multilingual speech recognition for Android 8+.
 * Whisper auto-detects the spoken language; Idraak's spoken replies remain Urdu.
 * The model is downloaded once; subsequent recognition needs no network.
 */
class OnDeviceVoiceController(
    context: Context,
    private val onText: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onComplete: (() -> Unit)? = null,
    private val initialAudio: FloatArray? = null,
    private val onAudioCaptured: ((FloatArray) -> Boolean)? = null,
    private val challengeAudio: FloatArray? = null,
    private val expectedChallenge: String? = null,
    private val onChallengeRejected: (() -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val workerActive = AtomicBoolean(false)
    private val destroyRequested = AtomicBoolean(false)
    private val recognizerLock = Any()
    // Serializes AudioRecord start/stop/release so destroy() cannot race a late startRecording().
    private val recorderLock = Any()
    private val modelManager = OfflineWhisperModelManager(appContext)
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var recognizer: OfflineRecognizer? = null

    fun start(): Boolean = synchronized(recognizerLock) {
        if (destroyRequested.get()) {
            onStatus("وائس کنٹرولر بند ہو چکا ہے۔ دوبارہ شروع کرنے کے لیے نیا کنٹرولر بنائیں۔")
            return@synchronized false
        }
        if (!running.compareAndSet(false, true)) {
            onStatus("آواز پہلے سے سنی جا رہی ہے۔")
            return@synchronized false
        }
        workerActive.set(true)
        val worker = Thread({
            try {
                val files = modelManager.prepare { percent ->
                    onStatus("پہلی بار آف لائن وائس ماڈل ڈاؤن لوڈ ہو رہا ہے: $percent%")
                }
                if (!running.get()) return@Thread
                IdraakDiagnostics.recordEvent(appContext, "offline_voice_model_ready")

                val activeRecognizer = synchronized(recognizerLock) {
                    if (!running.get() || destroyRequested.get()) return@Thread
                    recognizer ?: createRecognizer(files).also {
                        recognizer = it
                    }
                }
                if (!running.get()) return@Thread

                val challengeSamples = challengeAudio
                if (challengeSamples != null) {
                    val expected = expectedChallenge
                    val speakerAccepted = try {
                        challengeSamples.size >= MIN_SAMPLES &&
                            (onAudioCaptured?.invoke(challengeSamples) ?: true)
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(appContext, "voice.challenge_speaker_verification", error)
                        false
                    }
                    if (!speakerAccepted || expected.isNullOrBlank()) {
                        IdraakDiagnostics.recordEvent(appContext, "voice.challenge_speaker_rejected")
                        onStatus("آواز کی تصدیق نہیں ہوئی۔ دوبارہ Idraak کہیں۔")
                        onChallengeRejected?.invoke()
                        return@Thread
                    }

                    val challengeStream = activeRecognizer.createStream()
                    val challengeText = try {
                        challengeStream.acceptWaveform(challengeSamples, SAMPLE_RATE)
                        activeRecognizer.decode(challengeStream)
                        activeRecognizer.getResult(challengeStream).text.trim()
                    } finally {
                        challengeStream.release()
                    }
                    if (!VoiceChallengePolicy.matches(expected, challengeText)) {
                        IdraakDiagnostics.recordEvent(appContext, "voice.challenge_phrase_rejected")
                        onStatus("چیلنج کے الفاظ درست نہیں ملے۔ دوبارہ Idraak کہیں۔")
                        onChallengeRejected?.invoke()
                        return@Thread
                    }
                    IdraakDiagnostics.recordEvent(appContext, "voice.challenge_response_accepted")
                }

                onStatus("آف لائن وائس تیار ہے۔ اب اپنا حکم بتائیں۔")
                val samples = recordUntilSilence(initialAudio)
                if (!running.get()) return@Thread
                IdraakDiagnostics.recordEvent(
                    appContext,
                    if (samples.size >= MIN_SAMPLES) "offline_voice_audio_captured"
                    else "offline_voice_no_speech_detected"
                )
                if (samples.size < MIN_SAMPLES) {
                    onStatus("آواز واضح نہیں ملی۔ دوبارہ کوشش کریں۔")
                    return@Thread
                }

                // Background conversational turns must pass the owner-speaker gate
                // before Whisper sees the audio or any command can be executed.
                val audioAccepted = try {
                    onAudioCaptured?.invoke(samples) ?: true
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(appContext, "voice.owner_verification", error)
                    false
                }
                if (!audioAccepted) {
                    IdraakDiagnostics.recordEvent(appContext, "offline_voice_owner_verification_rejected")
                    return@Thread
                }

                onStatus("آپ کی آواز سمجھ رہا ہوں…")
                val stream = activeRecognizer.createStream()
                try {
                    // recordUntilSilence() already returns a compact primitive buffer;
                    // avoid allocating a second boxed-List-to-array copy on low-memory devices.
                    stream.acceptWaveform(samples, SAMPLE_RATE)
                    activeRecognizer.decode(stream)
                    val result = activeRecognizer.getResult(stream)
                    if (result.text.isNotBlank()) {
                        IdraakDiagnostics.recordEvent(appContext, "offline_voice_recognition_completed")
                        onText(result.text.trim())
                    } else {
                        IdraakDiagnostics.recordEvent(appContext, "offline_voice_recognition_empty")
                        onStatus("بات سمجھ نہیں آئی۔ دوبارہ صاف اور واضح بولیں۔")
                    }
                } finally {
                    stream.release()
                }
            } catch (error: Exception) {
                // destroy() intentionally stops AudioRecord to unblock a pending read.
                // That shutdown path is expected and must not create a false issue report.
                if (running.get() && !destroyRequested.get()) {
                    IdraakDiagnostics.recordNonFatal(appContext, "voice.offline_recognition", error)
                    if (challengeAudio != null) {
                        // Any failure in a challenge-protected turn fails closed. Never
                        // fall through to an unchallenged command-capture retry.
                        try { onChallengeRejected?.invoke() } catch (_: Exception) { }
                    }
                    onStatus("آف لائن وائس شروع نہیں ہو سکی: " + (error.message ?: "دوبارہ کوشش کریں۔"))
                }
            } finally {
                releaseRecorder()
                running.set(false)
                synchronized(recognizerLock) {
                    workerActive.set(false)
                    if (destroyRequested.get()) releaseRecognizerLocked()
                }
                try {
                    onComplete?.invoke()
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(appContext, "voice.completion_callback", error)
                    // Completion notification must not crash the voice worker.
                }
            }
        }, "idraak-offline-whisper")
        try {
            worker.start()
        } catch (error: Exception) {
            workerActive.set(false)
            running.set(false)
            IdraakDiagnostics.recordNonFatal(appContext, "voice.offline_worker_start", error)
            onStatus("آف لائن وائس ورکر شروع نہیں ہو سکا۔ دوبارہ کوشش کریں۔")
            return@synchronized false
        }
        return true
    }

    private fun createRecognizer(files: OfflineWhisperModelManager.ModelFiles): OfflineRecognizer {
        val model = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = files.encoder.absolutePath,
                decoder = files.decoder.absolutePath,
                language = VoiceLanguagePolicy.recognitionLanguage,
                task = "transcribe",
                tailPaddings = 300
            ),
            tokens = files.tokens.absolutePath,
            numThreads = 2,
            provider = "cpu"
        )
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = model,
            decodingMethod = "greedy_search"
        )
        return OfflineRecognizer(config = config)
    }

    private fun recordUntilSilence(initialSamples: FloatArray?): FloatArray {
        // Validate wake-word pre-roll before allocating native microphone resources.
        // A malformed/oversized seed must not leak AudioRecord or attached AudioFX handles.
        val seed = initialSamples.orEmpty()
        require(seed.size <= SAMPLE_RATE * MAX_RECORD_SECONDS) {
            "Initial wake-word verification audio is too long."
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) throw IllegalStateException("مائیکروفون دستیاب نہیں۔")

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer * 2, SAMPLE_RATE)
        )
        audioRecord = recorder
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Exception) { }
            throw IllegalStateException("مائیکروفون شروع نہیں ہو سکا۔")
        }
        val audioEffects = VoiceAudioEffects.attach(
            appContext,
            recorder.audioSessionId,
            "voice.offline_capture"
        )

        val buffer = ShortArray(SAMPLE_RATE / 10)
        // Primitive storage avoids hundreds of thousands of boxed Float objects on
        // Android 9 devices. One extra read-buffer allows the final read to cross the
        // nominal duration boundary without writing beyond this array.
        val collected = FloatArray(SAMPLE_RATE * MAX_RECORD_SECONDS + buffer.size)
        seed.copyInto(collected)
        var speechDetected = false
        var quietSamples = 0
        var totalSamples = seed.size
        var seedOffset = 0
        while (seedOffset < seed.size) {
            val frameCount = minOf(buffer.size, seed.size - seedOffset)
            var frameEnergy = 0.0
            for (index in seedOffset until seedOffset + frameCount) {
                val value = seed[index].toDouble()
                frameEnergy += value * value
            }
            if (kotlin.math.sqrt(frameEnergy / frameCount) >= SPEECH_RMS_THRESHOLD) {
                speechDetected = true
                quietSamples = 0
            } else if (speechDetected) {
                quietSamples += frameCount
            }
            seedOffset += frameCount
        }
        var consecutiveEmptyReads = 0
        val silenceLimit = SAMPLE_RATE * SILENCE_SECONDS
        if (seed.isNotEmpty()) {
            IdraakDiagnostics.recordEvent(appContext, "offline_voice_wake_preroll_attached")
        }

        try {
            // Serialize start with destroy(). If the Activity/service was stopped while
            // AudioRecord was being constructed, never start a microphone after that stop.
            val started = synchronized(recorderLock) {
                if (!running.get() || destroyRequested.get()) {
                    false
                } else {
                    audioRecord = recorder
                    recorder.startRecording()
                    true
                }
            }
            if (!started) return FloatArray(0)
            IdraakDiagnostics.recordEvent(appContext, "offline_voice_microphone_started")
            while (running.get() && totalSamples < SAMPLE_RATE * MAX_RECORD_SECONDS &&
                (!speechDetected || quietSamples < silenceLimit)
            ) {
                // After a wake phrase, give the user a short window to begin speaking.
                // If no speech starts, release the microphone and return to wake-word mode.
                if (!speechDetected && totalSamples >= SAMPLE_RATE * NO_SPEECH_TIMEOUT_SECONDS) break
                val count = recorder.read(buffer, 0, buffer.size)
                when (AudioReadPolicy.classify(count)) {
                    AudioReadPolicy.Outcome.FAILURE ->
                        throw IllegalStateException("مائیکروفون سے آواز پڑھنے میں خرابی ہوئی۔")
                    AudioReadPolicy.Outcome.RETRY -> {
                        consecutiveEmptyReads++
                        if (!AudioReadPolicy.shouldRetryEmptyRead(consecutiveEmptyReads)) {
                            throw IllegalStateException("مائیکروفون مسلسل خالی آڈیو دے رہا ہے۔")
                        }
                        if (!AudioReadPolicy.pauseBeforeRetry()) break
                        else continue
                    }
                    AudioReadPolicy.Outcome.PROCESS -> consecutiveEmptyReads = 0
                }

                var energy = 0.0
                for (index in 0 until count) {
                    val value = buffer[index].toFloat() / 32768.0f
                    collected[totalSamples + index] = value
                    energy += value * value
                }
                totalSamples += count

                val rms = kotlin.math.sqrt(energy / count)
                if (rms >= SPEECH_RMS_THRESHOLD) {
                    if (!speechDetected) {
                        IdraakDiagnostics.recordEvent(appContext, "offline_voice_speech_detected")
                    }
                    speechDetected = true
                    quietSamples = 0
                } else if (speechDetected) {
                    quietSamples += count
                    if (quietSamples >= silenceLimit) break
                }
            }
        } finally {
            audioEffects.release()
            synchronized(recorderLock) {
                if (audioRecord === recorder) audioRecord = null
                try { recorder.stop() } catch (_: Exception) { }
                try { recorder.release() } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(appContext, "voice.audio_recorder_cleanup", error)
                }
            }
        }

        return if (speechDetected) collected.copyOf(totalSamples) else FloatArray(0)
    }

    private fun releaseRecorder() {
        synchronized(recorderLock) {
            val recorder = audioRecord
            audioRecord = null
            if (recorder != null) {
                try { recorder.stop() } catch (_: Exception) { }
                try { recorder.release() } catch (_: Exception) { }
            }
        }
    }

    fun destroy() {
        // Interrupt a model download immediately; cancel() never waits for prepare()'s monitor.
        modelManager.cancel()
        IdraakDiagnostics.recordEvent(appContext, "offline_voice_controller_destroy_requested")
        synchronized(recognizerLock) {
            destroyRequested.set(true)
            // Share the start/stop lock so a microphone cannot pass its start check
            // concurrently with this explicit stop request.
            synchronized(recorderLock) {
                running.set(false)
                try { audioRecord?.stop() } catch (_: Exception) { }
            }
            // Native recognizer memory must not be released while the worker is using it.
            if (!workerActive.get()) releaseRecognizerLocked()
        }
    }

    /** Must be called while holding recognizerLock. */
    private fun releaseRecognizerLocked() {
        val active = recognizer
        recognizer = null
        try {
            active?.release()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(appContext, "voice.recognizer_cleanup", error)
            // Cleanup must not crash the activity or foreground voice service.
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MIN_SAMPLES = 4_800
        private const val SILENCE_SECONDS = 1.2
        private const val MAX_RECORD_SECONDS = 15
        private const val NO_SPEECH_TIMEOUT_SECONDS = 10
        private const val SPEECH_RMS_THRESHOLD = 0.012
    }
}
