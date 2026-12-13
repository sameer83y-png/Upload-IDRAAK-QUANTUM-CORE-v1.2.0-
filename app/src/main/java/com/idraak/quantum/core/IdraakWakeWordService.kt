package com.idraak.quantum.core

import com.idraak.quantum.IdraakDiagnostics
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import com.idraak.quantum.MainActivity
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * User-started foreground microphone service. It listens only for the configured wake phrase,
 * then hands the microphone to the existing offline Whisper recognizer for one command.
 */
class IdraakWakeWordService : Service() {
    @Volatile private var active = false
    private val stopping = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var cpuWakeLock: PowerManager.WakeLock? = null
    @Volatile private var wakeWordModelManager: WakeWordModelManager? = null
    @Volatile private var spotter: KeywordSpotter? = null
    @Volatile private var wakeStream: com.k2fsa.sherpa.onnx.OnlineStream? = null
    @Volatile private var voiceController: OnDeviceVoiceController? = null
    @Volatile private var ownerVoiceVerifier: OwnerVoiceVerifier? = null
    @Volatile private var activeFamilySpeakerId: String? = null
    @Volatile private var activeFamilySpeakerName: String? = null
    private val greetedFamilyNames = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var conversationalCapture = false
    @Volatile private var commandDetectedInCapture = false
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var ttsInitialized = false
    @Volatile private var pendingSpeech: String? = null
    private val speechPending = AtomicBoolean(false)
    // Invalidates neural audio already being generated when the user interrupts speech.
    private val speechGeneration = AtomicLong(0L)
    // Prevent an interrupted recognizer's late completion callback from racing a new capture.
    private val captureGeneration = AtomicLong(0L)
    private val interruptCapturePending = AtomicBoolean(false)
    private val presenceHandoffRequested = AtomicBoolean(false)
    private val challengeInProgress = AtomicBoolean(false)
    @Volatile private var userPresentReceiverRegistered = false
    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_USER_PRESENT || stopping.get() || !active) return
            val optedIn = getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getBoolean("voice_background_enabled", false)
            if (!optedIn || speechPending.get() || voiceController != null || challengeInProgress.get()) return
            if (!presenceHandoffRequested.compareAndSet(false, true)) return
            IdraakDiagnostics.recordEvent(applicationContext, "voice_user_unlocked_presence_check_requested")
            // The service is already running as a user-enabled microphone foreground
            // service. Stop only its wake-word recorder; the worker releases it before
            // opening the one-shot speaker-identification capture.
            try { recorder?.stop() } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.user_present_handoff", error)
            }
        }
    }
    private val restartRequested = AtomicBoolean(false)
    private val neuralWorker = Executors.newSingleThreadExecutor()
    @Volatile private var neuralTts: OfflineUrduNeuralTts? = null
    @Volatile private var neuralTrack: AudioTrack? = null
    @Volatile private var bargeInMonitor: VoiceBargeInMonitor? = null
    @Volatile private var neuralFailedForSession = false
    @Volatile private var progressSpeechLatch: CountDownLatch? = null
    private val progressSpeechFailed = AtomicBoolean(false)
    @Volatile private var lastOwnerNoticeAt = 0L

    override fun onCreate() {
        super.onCreate()
        createChannel()
        registerUserPresentReceiver()
        tts = TextToSpeech(applicationContext) { status ->
            ttsInitialized = true
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                ttsReady = engine != null && configureSavedUrduSpeech(engine)
                if (!ttsReady) {
                    pendingSpeech = null
                    speechPending.set(false)
                    updateNotification("Urdu speech voice unavailable. Install an Urdu (Pakistan) TTS voice.")
                    if (restartRequested.get()) restartWakeWordListening()
                }
                val listenerResult = try {
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit

                        override fun onDone(utteranceId: String?) {
                            if (!VoiceUtterancePolicy.shouldResumeListening(utteranceId)) {
                                // Progress speech runs inside command execution. It must not
                                // release the final-reply speech latch or restart microphone capture.
                                progressSpeechFailed.set(false)
                                progressSpeechLatch?.countDown()
                                return
                            }
                            finishSpeechAndResumeListening()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (!VoiceUtterancePolicy.shouldResumeListening(utteranceId)) {
                                progressSpeechFailed.set(true)
                                progressSpeechLatch?.countDown()
                                return
                            }
                            IdraakDiagnostics.recordEvent(applicationContext, "expected_wake_service_tts_utterance_failed")
                            finishSpeechAndResumeListening()
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (!VoiceUtterancePolicy.shouldResumeListening(utteranceId)) {
                                progressSpeechFailed.set(true)
                                progressSpeechLatch?.countDown()
                                return
                            }
                            IdraakDiagnostics.recordEvent(applicationContext, "expected_wake_service_tts_utterance_failed")
                            finishSpeechAndResumeListening()
                        }
                    }) ?: TextToSpeech.ERROR
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext, "voice.device_tts_listener", error
                    )
                    TextToSpeech.ERROR
                }
                if (listenerResult == TextToSpeech.ERROR) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext, "voice.device_tts_listener",
                        IllegalStateException("Text-to-speech progress listener could not be registered.")
                    )
                    ttsReady = false
                    pendingSpeech = null
                    speechPending.set(false)
                    updateNotification("Urdu speech progress tracking is unavailable on this device.")
                    // A command may already have completed while TTS initialized. If
                    // progress callbacks are unavailable, do not strand the service
                    // with neither speech completion nor a microphone restart.
                    if (restartRequested.get()) restartWakeWordListening()
                } else {
                    speakPendingIfReady()
                }
            } else {
                IdraakDiagnostics.recordEvent(applicationContext, "expected_wake_service_tts_initialization_unavailable")
                ttsReady = false
                pendingSpeech = null
                speechPending.set(false)
                updateNotification("Text-to-speech is unavailable on this device.")
                if (restartRequested.get()) restartWakeWordListening()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // stopAssistant() durably clears the opt-in before releasing the microphone.
            stopAssistant()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_INTERRUPT_SPEECH) {
            interruptSpeechAndListen()
            return START_STICKY
        }
        if (!VoiceBackgroundPolicy.shouldAcceptServiceStart(
                getSharedPreferences("idraak_settings", MODE_PRIVATE)
                    .getBoolean("voice_background_enabled", false)
            )
        ) {
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "voice_service_start_blocked_by_user_preference"
            )
            stopSelf()
            return START_NOT_STICKY
        }
        if (active) return START_STICKY
        if (!OwnerVoiceProfileStore(this).hasProfile()) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            IdraakDiagnostics.recordEvent(applicationContext, "voice_service_start_blocked_owner_profile_missing")
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            IdraakDiagnostics.recordEvent(applicationContext, "voice_service_start_rejected_microphone_permission_missing")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!canShowForegroundNotification(this)) {
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "voice_service_start_rejected_notifications_unavailable"
            )
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            // Keep the local wake-word decoder scheduled while the screen is off.
            // This is held only for the user's explicit foreground-listening opt-in.
            acquireCpuWakeLock()
        } catch (error: Exception) {
            releaseCpuWakeLock()
            try { stopForeground(true) } catch (_: Exception) { }
            getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.foreground_start", error)
            IdraakDiagnostics.recordEvent(applicationContext, "voice_service_start_failed_foreground")
            stopSelf()
            return START_NOT_STICKY
        }
        active = true
        stopping.set(false)
        IdraakDiagnostics.recordEvent(applicationContext, "voice_service_started")
        try {
            Thread({ listenForWakeWord() }, "idraak-wake-word").start()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.wake_word_worker_start", error)
            stopAssistant()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun listenForWakeWord() {
        var stream: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var kws: KeywordSpotter? = null
        var audioEffects: VoiceAudioEffects? = null
        // Once the wake phrase is handed to command capture, its completion callback
        // owns the next listener restart. The old worker must not stop the service.
        var commandHandoffStarted = false
        try {
            val activeOwnerVerifier = synchronized(this) {
                ownerVoiceVerifier ?: OwnerVoiceVerifier(this).also { ownerVoiceVerifier = it }
            }
            activeOwnerVerifier.prepare()
            if (stopping.get()) return
            if (!activeOwnerVerifier.isEnrolled()) {
                throw IllegalStateException("Owner voice profile is not enrolled.")
            }
            val modelManager = WakeWordModelManager(this)
            wakeWordModelManager = modelManager
            if (stopping.get()) {
                modelManager.cancel()
                return
            }
            val files = try {
                modelManager.prepare()
            } finally {
                if (wakeWordModelManager === modelManager) wakeWordModelManager = null
            }
            IdraakDiagnostics.recordEvent(applicationContext, "wake_word_model_files_ready")
            if (stopping.get()) return
            val model = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = files.encoder.absolutePath,
                    decoder = files.decoder.absolutePath,
                    joiner = files.joiner.absolutePath
                ),
                tokens = files.tokens.absolutePath,
                numThreads = 2,
                provider = "cpu",
                modelType = "zipformer2"
            )
            val createdSpotter = KeywordSpotter(config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = model,
                keywordsFile = files.keywords.absolutePath,
                keywordsScore = 1.5f,
                keywordsThreshold = 0.25f
            ))
            kws = createdSpotter
            spotter = createdSpotter
            IdraakDiagnostics.recordEvent(applicationContext, "wake_word_spotter_initialized")
            val activeSpotter = createdSpotter
            IdraakDiagnostics.recordEvent(applicationContext, "wake_word_stream_creation_started")
            val keywordLine = WakePhraseTokenPolicy.normalizeKeywordLine(
                files.keywords.readText()
            ) ?: throw IllegalStateException(
                "Installed wake phrase file is empty or malformed."
            )
            // The configured keyword-file overload is the primary Sherpa path.
            // If native stream creation fails, createValidatedWakeStream retries with
            // this exact keyword line after it has been validated against the model vocabulary.
            val createdStream = try {
                createValidatedWakeStream(activeSpotter, keywordLine)
            } catch (streamError: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext,
                    "voice.wake_word_stream_creation",
                    streamError
                )
                throw IllegalStateException(
                    "Sherpa could not create a usable wake-word stream from the validated Idraak keyword line.",
                    streamError
                )
            }
            IdraakDiagnostics.recordEvent(applicationContext, "wake_word_stream_created")
            stream = createdStream
            wakeStream = createdStream
            val activeStream = createdStream
            if (activeStream.ptr == 0L) throw IllegalStateException("Wake phrase could not be configured.")
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) throw IllegalStateException("Microphone is unavailable.")
            val audio = AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer * 2, SAMPLE_RATE)
            )
            recorder = audio
            if (audio.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Microphone could not start.")
            audioEffects = VoiceAudioEffects.attach(
                applicationContext,
                audio.audioSessionId,
                "voice.wake_word_capture"
            )
            audio.startRecording()
            IdraakDiagnostics.recordEvent(applicationContext, "wake_word_microphone_started")
            updateNotification("Idraak is listening for its wake phrase")
            val buffer = ShortArray(SAMPLE_RATE / 10)
            var consecutiveEmptyReads = 0
            while (!stopping.get() && !presenceHandoffRequested.get()) {
                val count = audio.read(buffer, 0, buffer.size)
                when (AudioReadPolicy.classify(count)) {
                    AudioReadPolicy.Outcome.FAILURE ->
                        throw IllegalStateException("Microphone read failed (code $count).")
                    AudioReadPolicy.Outcome.RETRY -> {
                        consecutiveEmptyReads++
                        if (!AudioReadPolicy.shouldRetryEmptyRead(consecutiveEmptyReads)) {
                            throw IllegalStateException("Microphone repeatedly returned empty audio.")
                        }
                        if (!AudioReadPolicy.pauseBeforeRetry()) break
                        else continue
                    }
                    AudioReadPolicy.Outcome.PROCESS -> consecutiveEmptyReads = 0
                }
                val samples = FloatArray(count) { buffer[it] / 32768.0f }
                activeStream.acceptWaveform(samples, SAMPLE_RATE)
                while (activeSpotter.isReady(activeStream)) {
                    activeSpotter.decode(activeStream)
                    val keyword = activeSpotter.getResult(activeStream).keyword
                    if (keyword.isNotBlank()) {
                        IdraakDiagnostics.recordEvent(applicationContext, "wake_phrase_detected")
                        activeSpotter.reset(activeStream)
                        updateNotification("Idraak woke up. Speak your command.")
                        stopWakeRecorder(audio, activeStream, activeSpotter, audioEffects)
                        audioEffects = null
                        recorder = null
                        wakeStream = null
                        // These local references are also released in the worker's finally block.
                        // Clear them here after the handoff so native Sherpa resources are released
                        // exactly once rather than being released again during stack unwinding.
                        stream = null
                        spotter = null
                        activeSpotter.release()
                        kws = null

                        presenceHandoffRequested.set(false)
                        challengeInProgress.set(true)
                        val challenge = VoiceChallengePolicy.create()
                        if (!speakChallengeAndWait(challenge)) {
                            challengeInProgress.set(false)
                            conversationalCapture = false
                            commandHandoffStarted = true
                            updateNotification("Urdu voice challenge could not be spoken. Listening remains active.")
                            restartRequested.set(true)
                            return
                        }
                        val challengeAudio = try {
                            OwnerVoiceVerifier.captureChallengeSample(this)
                        } catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(
                                applicationContext,
                                "voice.challenge_capture",
                                error
                            )
                            null
                        }
                        if (stopping.get()) {
                            challengeInProgress.set(false)
                            return
                        }
                        if (challengeAudio == null) {
                            challengeInProgress.set(false)
                            conversationalCapture = false
                            commandHandoffStarted = true
                            updateNotification("Voice challenge could not be recorded. Say Idraak to try again.")
                            restartRequested.set(true)
                            return
                        }
                        challengeInProgress.set(false)
                        commandHandoffStarted = true
                        conversationalCapture = true
                        IdraakDiagnostics.recordEvent(applicationContext, "wake_word_challenge_pending")
                        IdraakDiagnostics.recordEvent(applicationContext, "wake_word_command_handoff_started")
                        try {
                            captureCommand(
                                challengeAudio = challengeAudio,
                                expectedChallenge = challenge
                            )
                        } catch (error: Exception) {
                            commandHandoffStarted = false
                            throw error
                        }
                        return
                    }
                }
            }
        } catch (error: Exception) {
            // Stopping the service intentionally interrupts AudioRecord.read(). That shutdown
            // signal is expected and must not create a false diagnostic issue.
            if (!stopping.get() && !presenceHandoffRequested.get()) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.wake_word_loop", error)
                updateNotification("Voice service stopped: " + (error.message ?: "microphone error"))
            }
        } finally {
            stream?.let { try { it.release() } catch (_: Exception) { } }
            audioEffects?.release()
            audioEffects = null
            val audio = recorder
            if (audio != null) {
                try { audio.stop() } catch (_: Exception) { }
                try { audio.release() } catch (_: Exception) { }
                recorder = null
            }
            kws?.let { try { it.release() } catch (_: Exception) { } }
            wakeStream = null
            spotter = null
            if (!stopping.get() && active && voiceController == null && !commandHandoffStarted && !presenceHandoffRequested.get()) {
                // Stop only when wake-word setup failed before a command recognizer
                // successfully took ownership. A completed capture may already have
                // scheduled the next wake-word worker.
                stopAssistant()
            }
        }
        if (presenceHandoffRequested.compareAndSet(true, false) &&
            !stopping.get() && active && voiceController == null
        ) {
            conversationalCapture = true
            updateNotification("فون کھل گیا ہے۔ آواز کی تصدیق کے لیے بولیں۔")
            try {
                beginPresenceChallengeCapture()
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.user_present_capture", error)
                stopAssistant()
            }
        } else if (commandHandoffStarted && voiceController == null &&
            restartRequested.compareAndSet(true, false) && !stopping.get() && active
        ) {
            try {
                Thread({ listenForWakeWord() }, "idraak-wake-challenge-retry").start()
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.challenge_retry", error)
                stopAssistant()
            }
        }
    }

    private fun registerUserPresentReceiver() {
        if (userPresentReceiverRegistered) return
        try {
            val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(userPresentReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(userPresentReceiver, filter)
            }
            userPresentReceiverRegistered = true
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.user_present_receiver", error)
        }
    }

    private fun unregisterUserPresentReceiver() {
        if (!userPresentReceiverRegistered) return
        userPresentReceiverRegistered = false
        try { unregisterReceiver(userPresentReceiver) } catch (_: Exception) { }
    }

    private fun createValidatedWakeStream(
        activeSpotter: KeywordSpotter,
        explicitKeywords: String
    ): com.k2fsa.sherpa.onnx.OnlineStream {
        // The official Sherpa path uses the keyword file supplied in KeywordSpotterConfig.
        // Prefer it first; the explicit-keyword overload is a compatibility fallback for
        // AAR/runtime combinations that fail to load the configured keyword file.
        var configuredError: Exception? = null
        val configuredStream = try {
            activeSpotter.createStream()
        } catch (error: Exception) {
            configuredError = error
            null
        }

        if (configuredStream != null &&
            WakeWordNativeHandlePolicy.isUsable(configuredStream.ptr)
        ) {
            return configuredStream
        }

        // Some native/AAR combinations return a wrapper with a zero pointer
        // instead of throwing. Treat that as a failed configured attempt too,
        // release the wrapper, and try the validated explicit keyword line.
        if (configuredStream != null) {
            try { configuredStream.release() } catch (_: Exception) { }
            configuredError = IllegalStateException(
                "Sherpa returned an unusable configured wake-word stream (native pointer is zero)."
            )
        }
        IdraakDiagnostics.recordEvent(
            applicationContext,
            "wake_word_configured_stream_failed_retrying_explicit"
        )

        val explicitStream = try {
            activeSpotter.createStream(explicitKeywords)
        } catch (explicitError: Exception) {
            configuredError?.let(explicitError::addSuppressed)
            throw IllegalStateException(
                "Sherpa could not create a wake-word stream using either configured or explicit validated keywords.",
                explicitError
            )
        }

        if (!WakeWordNativeHandlePolicy.isUsable(explicitStream.ptr)) {
            try { explicitStream.release() } catch (_: Exception) { }
            val failure = IllegalStateException(
                "Sherpa returned an unusable explicit wake-word stream (native pointer is zero)."
            )
            configuredError?.let(failure::addSuppressed)
            throw failure
        }
        return explicitStream
    }

    private fun stopWakeRecorder(
        audio: AudioRecord,
        stream: com.k2fsa.sherpa.onnx.OnlineStream,
        kws: KeywordSpotter,
        audioEffects: VoiceAudioEffects?
    ) {
        audioEffects?.release()
        try { audio.stop() } catch (_: Exception) { }
        try { audio.release() } catch (_: Exception) { }
        try { stream.release() } catch (_: Exception) { }
    }

    private fun speakChallengeAndWait(challenge: String): Boolean {
        if (stopping.get()) return false
        val prompt = "براہ کرم یہ الفاظ دہرائیں: $challenge"
        updateNotification("آواز کی تصدیق کے لیے یہ الفاظ دہرائیں: $challenge")

        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        if (preferences.getBoolean("voice_use_neural", false)) {
            try {
                val neural = neuralTts ?: OfflineUrduNeuralTts(applicationContext).also { neuralTts = it }
                if (neural.isModelReady()) {
                    val generation = speechGeneration.incrementAndGet()
                    val audio = neural.generate(
                        prompt,
                        preferences.getFloat("voice_speech_rate", 1.0f)
                    )
                    if (stopping.get() || speechGeneration.get() != generation) return false
                    playNeuralAudio(audio, generation)
                    return !stopping.get() && speechGeneration.get() == generation
                }
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.challenge_neural_tts", error)
            }
        }

        if (!ttsInitialized || !ttsReady) return false
        val engine = tts ?: return false
        val latch = CountDownLatch(1)
        if (progressSpeechLatch != null) return false
        progressSpeechFailed.set(false)
        progressSpeechLatch = latch
        return try {
            val result = engine.speak(
                prompt,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "idraak-execution-progress"
            )
            val completed = result != TextToSpeech.ERROR &&
                latch.await(CHALLENGE_TTS_TIMEOUT_SECONDS, TimeUnit.SECONDS) &&
                !progressSpeechFailed.get()
            if (!completed) {
                try { engine.stop() } catch (_: Exception) { }
            }
            completed
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.challenge_tts", error)
            try { engine.stop() } catch (_: Exception) { }
            false
        } finally {
            if (progressSpeechLatch === latch) progressSpeechLatch = null
        }
    }

    private fun beginPresenceChallengeCapture() {
        if (stopping.get() || !active || !challengeInProgress.compareAndSet(false, true)) return
        val challenge = VoiceChallengePolicy.create()
        if (!speakChallengeAndWait(challenge)) {
            challengeInProgress.set(false)
            conversationalCapture = false
            updateNotification("Urdu voice challenge unavailable. Say Idraak to continue.")
            restartRequested.set(true)
            restartWakeWordListening()
            return
        }
        val challengeAudio = try {
            OwnerVoiceVerifier.captureChallengeSample(this)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.presence_challenge_capture", error)
            null
        }
        if (stopping.get()) {
            challengeInProgress.set(false)
            return
        }
        if (challengeAudio == null) {
            challengeInProgress.set(false)
            conversationalCapture = false
            updateNotification("Voice challenge could not be recorded. Say Idraak to try again.")
            restartRequested.set(true)
            restartWakeWordListening()
            return
        }
        challengeInProgress.set(false)
        conversationalCapture = true
        captureCommand(challengeAudio = challengeAudio, expectedChallenge = challenge)
    }

    private fun captureCommand(
        initialAudio: FloatArray? = null,
        challengeAudio: FloatArray? = null,
        expectedChallenge: String? = null
    ) {
        if (stopping.get()) return
        val captureSession = captureGeneration.incrementAndGet()
        val challengeRejected = AtomicBoolean(false)
        val speakerRejected = AtomicBoolean(false)
        // Speaker identity is valid for one captured utterance only. Clear it before
        // opening a new microphone session so an interrupted/empty previous capture
        // can never lend its Family permissions to a later command.
        activeFamilySpeakerId = null
        activeFamilySpeakerName = null
        commandDetectedInCapture = false
        val controller = OnDeviceVoiceController(
            this,
            onText = { text ->
                commandDetectedInCapture = true
                processRecognizedCommand(text)
            },
            onStatus = { status ->
                if (!stopping.get()) updateNotification(status)
            },
            onComplete = onComplete@{
                // destroy() unblocks the old AudioRecord worker. Start an interrupted
                // replacement only from this callback, after its recorder has been released.
                if (interruptCapturePending.compareAndSet(true, false)) {
                    voiceController = null
                    if (!stopping.get()) captureCommand()
                    return@onComplete
                }
                if (captureGeneration.get() != captureSession) return@onComplete
                if (challengeRejected.get() || speakerRejected.get()) {
                    voiceController?.destroy()
                    voiceController = null
                    conversationalCapture = false
                    restartRequested.set(true)
                    if (!speechPending.get()) restartWakeWordListening()
                    return@onComplete
                }
                IdraakDiagnostics.recordEvent(applicationContext, "voice_command_capture_completed")
                voiceController?.destroy()
                voiceController = null
                if (!stopping.get()) {
                    // After one wake phrase, keep taking turns without requiring the
                    // user to repeat "Idraak". Silence returns the service to wake-word mode.
                    if (!commandDetectedInCapture) conversationalCapture = false
                    restartRequested.set(true)
                    if (!speechPending.get()) {
                        if (conversationalCapture) finishSpeechAndResumeListening()
                        else restartWakeWordListening()
                    }
                }
            },
            initialAudio = initialAudio,
            challengeAudio = challengeAudio,
            expectedChallenge = expectedChallenge,
            onChallengeRejected = {
                challengeRejected.set(true)
                updateNotification("آواز یا چیلنج کی تصدیق نہیں ہوئی۔ دوبارہ Idraak کہیں۔")
            },
            onAudioCaptured = { samples ->
                val verification = if (stopping.get()) {
                    OwnerVoiceVerificationResult.UNAVAILABLE
                } else {
                    ownerVoiceVerifier?.verifyDetailed(samples)
                        ?: OwnerVoiceVerificationResult.UNAVAILABLE
                }
                when (verification) {
                    OwnerVoiceVerificationResult.MATCH -> {
                        activeFamilySpeakerId = null
                        activeFamilySpeakerName = null
                        IdraakDiagnostics.recordEvent(applicationContext, "wake_word_owner_verified")
                        true
                    }
                    OwnerVoiceVerificationResult.MISMATCH -> {
                        val familyMember = try {
                            ownerVoiceVerifier?.identifyFamilyMember(samples)
                        } catch (error: Exception) {
                            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.family_identification", error)
                            null
                        }
                        if (familyMember != null) {
                            activeFamilySpeakerId = familyMember.id
                            activeFamilySpeakerName = familyMember.displayName
                            IdraakDiagnostics.recordEvent(applicationContext, "wake_word_family_member_verified")
                            updateNotification("Family member recognized: ${familyMember.displayName}.")
                            true
                        } else {
                            activeFamilySpeakerId = null
                            activeFamilySpeakerName = null
                            speakerRejected.set(true)
                            IdraakDiagnostics.recordEvent(applicationContext, "wake_phrase_rejected_unknown_speaker")
                            updateNotification("Unknown speaker. Voice command blocked.")
                            speak("بھائی، آپ کون ہیں؟")
                            false
                        }
                    }
                    OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO -> {
                        activeFamilySpeakerId = null
                        activeFamilySpeakerName = null
                        speakerRejected.set(true)
                        IdraakDiagnostics.recordEvent(applicationContext, "wake_phrase_owner_check_insufficient_audio")
                        updateNotification("آواز واضح نہیں ملی۔ دوبارہ بولیں۔")
                        false
                    }
                    OwnerVoiceVerificationResult.UNAVAILABLE -> {
                        activeFamilySpeakerId = null
                        activeFamilySpeakerName = null
                        speakerRejected.set(true)
                        IdraakDiagnostics.recordEvent(applicationContext, "wake_phrase_owner_check_unavailable")
                        updateNotification("Voice verification unavailable. Command blocked.")
                        false
                    }
                }
            }
        )
        voiceController = controller
        IdraakDiagnostics.recordEvent(applicationContext, "voice_command_capture_started")
        try {
            if (!controller.start()) {
                // OnDeviceVoiceController already records its own worker-start failure.
                // Avoid a duplicate diagnostic entry and do not leave an active service
                // with no command-capture worker.
                if (voiceController === controller) voiceController = null
                controller.destroy()
                stopAssistant()
                return
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.command_capture_start", error)
            if (voiceController === controller) voiceController = null
            controller.destroy()
            throw error
        }
    }

    @Synchronized
    /**
     * Keep command processing failures from escaping the recognizer callback.
     * History/storage cleanup is guaranteed, and a usable Urdu reply is still spoken.
     */
    private fun processRecognizedCommand(text: String) {
        if (text.isBlank() || stopping.get()) return

        val speakerId = activeFamilySpeakerId
        val speakerName = activeFamilySpeakerName
        activeFamilySpeakerId = null
        activeFamilySpeakerName = null
        val processor = try {
            IdraakCommandProcessor(
                applicationContext,
                { state, _ -> if (state == "executing") announceExecutionProgress() },
                speakerId,
                speakerName
            )
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.processor_initialization", error)
            if (!stopping.get()) {
                speak("کمانڈ سسٹم شروع نہیں ہو سکا۔ براہ کرم دوبارہ کوشش کریں۔")
                updateNotification("Command processor could not be initialized.")
            }
            return
        }

        val processed = try {
            processor.process(text)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.command_processing", error)
            IdraakProcessingResult(
                false,
                "کمانڈ پروسیس نہیں ہو سکی: " +
                    (error.localizedMessage ?: "نامعلوم خرابی")
            )
        }

        val reply = if (!speakerName.isNullOrBlank() && greetedFamilyNames.add(speakerName)) {
            "جی $speakerName، Idraak حاضر ہے۔ ${processed.response}"
        } else processed.response
        try {
            if (!processed.handled) processor.recordExchange(text, reply)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.history_write", error)
            // Conversation history is optional; it must not suppress the spoken reply.
        } finally {
            try {
                processor.close()
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.processor_cleanup", error)
                // Store cleanup must not prevent the service from speaking/resuming.
            }
        }

        if (!stopping.get()) {
            speak(reply)
            updateNotification(
                "Command processed. Speak your next request; silence returns to wake-phrase mode."
            )
        }
    }

    /**
     * Announce the action before executing it. The command worker waits briefly for
     * speech completion so the final result does not cut the progress message off.
     */
    private fun announceExecutionProgress() {
        if (stopping.get()) return
        updateNotification("آپ کا حکم سمجھ گیا ہوں؛ اب اس پر عمل کر رہا ہوں۔")
        val engine = tts ?: return
        if (!ttsInitialized || !ttsReady) return
        val latch = CountDownLatch(1)
        progressSpeechLatch = latch
        val result = try {
            engine.speak(
                "آپ کا حکم سمجھ گیا ہوں۔ اب اس پر عمل کر رہا ہوں۔",
                TextToSpeech.QUEUE_FLUSH,
                null,
                "idraak-execution-progress"
            )
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.progress_speech", error)
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.ERROR) {
            if (progressSpeechLatch === latch) progressSpeechLatch = null
            return
        }
        try {
            latch.await(8, TimeUnit.SECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (progressSpeechLatch === latch) progressSpeechLatch = null
        }
    }

    /**
     * Keep background replies consistent with the Urdu voice selected in Settings.
     * If that exact installed voice is unavailable, fall back to the supported Urdu locale.
     */
    private fun configureSavedUrduSpeech(engine: TextToSpeech): Boolean {
        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        val selectedName = preferences.getString("voice_tts_name", null)
        val selectedVoice = engine.voices?.firstOrNull {
            it.name == selectedName && it.locale.language.equals("ur", ignoreCase = true)
        }
        val selectedResult = if (selectedVoice != null) {
            try {
                engine.setVoice(selectedVoice)
            } catch (_: Exception) {
                TextToSpeech.ERROR
            }
        } else {
            TextToSpeech.ERROR
        }
        val urduResult = if (selectedResult == TextToSpeech.SUCCESS) {
            TextToSpeech.SUCCESS
        } else {
            try {
                engine.setLanguage(Locale("ur", "PK"))
            } catch (_: Exception) {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
        // Urdu-only output: do not switch to an English voice if Urdu is missing.
        val languageResult = urduResult
        if (selectedResult != TextToSpeech.SUCCESS) {
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "expected_wake_service_saved_urdu_voice_fallback"
            )
        }
        if (languageResult < TextToSpeech.SUCCESS) {
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "expected_wake_service_urdu_locale_unavailable"
            )
        }
        try {
            val rateResult = engine.setSpeechRate(
                preferences.getFloat("voice_speech_rate", 1.0f).coerceIn(0.7f, 1.3f)
            )
            if (rateResult == TextToSpeech.ERROR) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext, "voice.device_tts_rate",
                    IllegalStateException("The selected speech rate could not be applied.")
                )
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.device_tts_rate", error)
        }
        try {
            val pitchResult = engine.setPitch(
                preferences.getFloat("voice_pitch", 1.0f).coerceIn(0.7f, 1.3f)
            )
            if (pitchResult == TextToSpeech.ERROR) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext, "voice.device_tts_pitch",
                    IllegalStateException("The selected speech pitch could not be applied.")
                )
            }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.device_tts_pitch", error)
        }
        return languageResult >= TextToSpeech.SUCCESS
    }

    private fun speak(message: String) {
        if (stopping.get()) return

        val preferences = getSharedPreferences("idraak_settings", MODE_PRIVATE)
        if (preferences.getBoolean("voice_use_neural", false) && !neuralFailedForSession) {
            try {
                val neural = neuralTts ?: OfflineUrduNeuralTts(applicationContext).also { neuralTts = it }
                // The background service never downloads the model. It uses neural speech only
                // after the user has downloaded it from the preview screen.
                if (neural.isModelReady()) {
                    pendingSpeech = null
                    speechPending.set(true)
                    val generation = speechGeneration.incrementAndGet()
                    try {
                        neuralWorker.execute {
                            try {
                                val audio = neural.generate(
                                    message,
                                    preferences.getFloat("voice_speech_rate", 1.0f)
                                )
                                if (!stopping.get() && speechGeneration.get() == generation) {
                                    playNeuralAudio(audio, generation)
                                }
                                if (!stopping.get() && speechGeneration.get() == generation) {
                                    finishSpeechAndResumeListening()
                                }
                            } catch (error: Exception) {
                                if (speechGeneration.get() != generation) return@execute
                                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.neural_tts_generation", error)
                                neuralFailedForSession = true
                                if (!stopping.get()) speakWithDeviceTts(message)
                            } finally {
                                // Do not release Sherpa while native generation is still running.
                                if (stopping.get()) releaseNeuralEngine()
                            }
                        }
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(applicationContext, "voice.neural_tts_setup", error)
                        neuralFailedForSession = true
                        speakWithDeviceTts(message)
                    }
                    return
                }
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "voice.neural_tts_readiness", error)
                neuralFailedForSession = true
                speakWithDeviceTts(message)
                return
            }
        }
        speakWithDeviceTts(message)
    }

    private fun speakWithDeviceTts(message: String) {
        if (stopping.get()) return
        val engine = tts
        if (engine == null || !ttsInitialized) {
            pendingSpeech = message
            speechPending.set(true)
            return
        }
        if (!ttsReady) {
            pendingSpeech = null
            speechPending.set(false)
            updateNotification("Reply is ready, but no supported Urdu speech voice is installed.")
            if (restartRequested.get()) restartWakeWordListening()
            return
        }
        pendingSpeech = null
        speechPending.set(true)
        val result = try {
            engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "idraak-background-reply")
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.device_tts_speak", error)
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.ERROR) {
            IdraakDiagnostics.recordEvent(
                applicationContext,
                "expected_wake_service_tts_speak_rejected"
            )
            finishSpeechAndResumeListening()
        } else {
            startBargeInMonitor()
        }
    }

    private fun playNeuralAudio(audio: OfflineUrduNeuralTts.FloatAudio, generation: Long) {
        if (speechGeneration.get() != generation || stopping.get()) return
        val minimum = AudioTrack.getMinBufferSize(
            audio.sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minimum > 0) { "Audio output is unavailable." }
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
        neuralTrack = track
        try {
            track.play()
            startBargeInMonitor()
            var offset = 0
            while (offset < audio.samples.size && !stopping.get() && speechGeneration.get() == generation) {
                val written = track.write(
                    audio.samples,
                    offset,
                    audio.samples.size - offset,
                    AudioTrack.WRITE_BLOCKING
                )
                check(written > 0) { "Neural audio playback stopped." }
                offset += written
            }
            while (!stopping.get() && speechGeneration.get() == generation &&
                track.playbackHeadPosition < audio.samples.size
            ) {
                Thread.sleep(20)
            }
        } finally {
            try { track.stop() } catch (_: Exception) { }
            track.release()
            neuralTrack = null
        }
    }

    @Synchronized
    private fun speakPendingIfReady() {
        if (stopping.get() || !ttsReady) return
        val message = pendingSpeech ?: return
        pendingSpeech = null
        speak(message)
    }

    /**
     * Explicit notification action for user-initiated barge-in. Android does not expose
     * reliable speech-onset detection while this service owns TTS output, so this stops
     * playback first and then hands the microphone to command capture.
     */
    /**
     * Automatic barge-in is attempted only when Android provides a functioning AEC
     * input session. Unsupported devices retain the explicit notification interrupt.
     */
    private fun startBargeInMonitor() {
        if (stopping.get() || !active || !speechPending.get()) return
        stopBargeInMonitor()
        val monitor = VoiceBargeInMonitor(applicationContext) { samples ->
            handleAutomaticBargeIn(samples)
        }
        // Publish the monitor before starting its worker. A quiet-room/user-speech
        // race can otherwise let the callback finish before this field is assigned,
        // leaving a stale monitor reference after automatic interruption.
        bargeInMonitor = monitor
        if (!monitor.start()) {
            if (bargeInMonitor === monitor) bargeInMonitor = null
            monitor.stop()
            updateNotification("Speaking. Automatic interruption is unavailable; use the notification Stop speech action.")
        }
    }

    private fun stopBargeInMonitor() {
        val monitor = bargeInMonitor
        bargeInMonitor = null
        monitor?.stop()
    }

    private fun handleAutomaticBargeIn(samples: FloatArray) {
        // The monitor has released its microphone before invoking this callback.
        // CAS prevents a simultaneous TTS completion or manual interrupt from
        // creating a second command-capture worker.
        if (stopping.get() || !active || !speechPending.compareAndSet(true, false)) return
        bargeInMonitor = null
        speechGeneration.incrementAndGet()
        pendingSpeech = null
        restartRequested.set(false)
        interruptCapturePending.set(false)
        try { tts?.stop() } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.barge_in_stop_tts", error)
        }
        try { neuralTrack?.pause() } catch (_: Exception) { }
        try { neuralTrack?.flush() } catch (_: Exception) { }
        try { neuralTrack?.stop() } catch (_: Exception) { }
        progressSpeechLatch?.countDown()
        conversationalCapture = true
        IdraakDiagnostics.recordEvent(applicationContext, "voice_automatic_barge_in")
        updateNotification("آپ کی بات سن رہا ہوں۔")
        try {
            captureCommand(samples)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.barge_in_command_handoff", error)
            stopAssistant()
        }
    }

    private fun interruptSpeechAndListen() {
        if (stopping.get() || !active || !speechPending.compareAndSet(true, false)) return
        stopBargeInMonitor()
        speechGeneration.incrementAndGet()
        pendingSpeech = null
        try { tts?.stop() } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.interrupt_device_tts", error)
        }
        try { neuralTrack?.pause() } catch (_: Exception) { }
        try { neuralTrack?.flush() } catch (_: Exception) { }
        try { neuralTrack?.stop() } catch (_: Exception) { }
        // Clear the pending restart before TTS.stop(), because some engines deliver
        // onError synchronously from stop(). Re-arm only the selected listener path below.
        restartRequested.set(false)
        IdraakDiagnostics.recordEvent(applicationContext, "voice_speech_interrupted_by_user")
        updateNotification("Speech stopped. Listening for your command.")
        if (conversationalCapture) {
            val currentController = voiceController
            if (currentController != null) {
                interruptCapturePending.set(true)
                currentController.destroy()
            } else {
                captureCommand()
            }
        } else {
            restartRequested.set(true)
            restartWakeWordListening()
        }
    }

    private fun finishSpeechAndResumeListening() {
        stopBargeInMonitor()
        speechPending.set(false)
        if (restartRequested.get() && !stopping.get()) {
            if (conversationalCapture) {
                if (restartRequested.compareAndSet(true, false)) captureCommand()
            } else {
                restartWakeWordListening()
            }
        }
    }

    private fun restartWakeWordListening() {
        if (stopping.get() || !active || speechPending.get()) return
        if (!restartRequested.compareAndSet(true, false)) return
        try {
            Thread({ listenForWakeWord() }, "idraak-wake-restart").start()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.wake_word_restart", error)
            stopAssistant()
        }
    }

    private fun stopAssistant(clearPreference: Boolean = true) {
        if (!stopping.compareAndSet(false, true)) return
        active = false
        // Clear the opt-in only for an explicit user stop or a fatal startup/worker
        // failure. onDestroy passes false so App Lock/system teardown can pause the
        // microphone without silently changing the user's background-listening choice.
        if (clearPreference) {
            val preferenceSaved = getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .edit().putBoolean("voice_background_enabled", false).commit()
            if (!preferenceSaved) {
                IdraakDiagnostics.recordNonFatal(
                    applicationContext,
                    "voice.stop_preference_save",
                    IllegalStateException("Could not durably clear the background voice opt-in.")
                )
            }
        }
        IdraakDiagnostics.recordEvent(applicationContext, "voice_service_stopped")
        // A stopped service must not retain a previously verified Family identity.
        stopBargeInMonitor()
        activeFamilySpeakerId = null
        activeFamilySpeakerName = null
        captureGeneration.incrementAndGet()
        interruptCapturePending.set(false)
        voiceController?.destroy()
        voiceController = null
        // Stop any first-run model download/extraction immediately; the worker still
        // owns and releases its native audio/model handles through its finally block.
        wakeWordModelManager?.cancel()
        // The wake-word worker owns AudioRecord, OnlineStream, and KeywordSpotter.
        // Stop the blocking read here, but let the worker's finally block release native
        // resources exactly once after it has exited the decode/read loop.
        try { recorder?.stop() } catch (_: Exception) { }
        pendingSpeech = null
        speechPending.set(false)
        tts?.stop()
        try { neuralTrack?.stop() } catch (_: Exception) { }
        speechGeneration.incrementAndGet()
        neuralWorker.shutdownNow()
        if (neuralWorker.isTerminated) releaseNeuralEngine()
        val verifier = ownerVoiceVerifier
        ownerVoiceVerifier = null
        if (verifier != null) {
            Thread({ verifier.release() }, "idraak-owner-voice-release").start()
        }
        releaseCpuWakeLock()
        stopForeground(true)
        stopSelf()
    }

    @Synchronized
    private fun acquireCpuWakeLock() {
        if (cpuWakeLock?.isHeld == true) return
        val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
            ?: throw IllegalStateException("Power manager is unavailable.")
        val wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:IdraakWakeWord"
        ).apply { setReferenceCounted(false) }
        wakeLock.acquire()
        cpuWakeLock = wakeLock
    }

    @Synchronized
    private fun releaseCpuWakeLock() {
        val wakeLock = cpuWakeLock ?: return
        cpuWakeLock = null
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.cpu_wake_lock_release", error)
        }
    }

    @Synchronized
    private fun releaseNeuralEngine() {
        try {
            neuralTts?.release()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "voice.neural_tts_cleanup", error)
            // Service teardown must continue even if native cleanup fails.
        } finally {
            neuralTts = null
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Idraak background voice", NotificationManager.IMPORTANCE_LOW
            ))
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, IdraakWakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Idraak voice assistant is active")
            .setContentText("Listening for 'Idraak' • Microphone active")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_play, "Interrupt speech", PendingIntent.getService(
                this, 3, Intent(this, IdraakWakeWordService::class.java).setAction(ACTION_INTERRUPT_SPEECH),
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            ))
            .addAction(android.R.drawable.ic_media_pause, "Stop listening", stop)
            .build()
    }

    /** Shows a separate notice so the wake-listening status cannot overwrite it immediately. */
    @Synchronized
    private fun notifyOwnerVoiceMismatch() {
        if (stopping.get()) return
        val now = SystemClock.elapsedRealtime()
        // Avoid repeatedly alerting when several nearby voices are rejected in succession.
        if (now - lastOwnerNoticeAt < OWNER_NOTICE_COOLDOWN_MS) return
        lastOwnerNoticeAt = now

        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    OWNER_NOTICE_CHANNEL_ID,
                    "Idraak owner verification",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }

        val open = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val message = "بھائی، تیری آواز آنر سے میچ نہیں ہوئی۔ میں صرف آنر کا کمانڈ مانتا ہوں۔"
        val notice = NotificationCompat.Builder(this, OWNER_NOTICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Idraak: آواز کی شناخت نہیں ہوئی")
            .setContentText("بھائی، تیری آواز آنر سے میچ نہیں ہوئی۔ میں صرف آنر کا کمانڈ مانتا ہوں۔")
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(OWNER_NOTICE_NOTIFICATION_ID, notice)
    }

    private fun updateNotification(message: String) {
        if (stopping.get()) return
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Idraak voice assistant")
            .setContentText(message.take(120))
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_play, "Interrupt speech",
                PendingIntent.getService(this, 3, Intent(this, IdraakWakeWordService::class.java).setAction(ACTION_INTERRUPT_SPEECH),
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
            .addAction(android.R.drawable.ic_media_pause, "Stop listening",
                PendingIntent.getService(this, 1, Intent(this, IdraakWakeWordService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        unregisterUserPresentReceiver()
        // A normal system stop (including App Lock pausing the microphone) is not
        // an explicit opt-out. Keep the user's background-listening preference.
        stopAssistant(clearPreference = false)
        tts?.shutdown()
        tts = null
        if (neuralWorker.isTerminated) releaseNeuralEngine()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.idraak.quantum.action.START_WAKE_WORD"
        const val ACTION_STOP = "com.idraak.quantum.action.STOP_WAKE_WORD"
        const val ACTION_INTERRUPT_SPEECH = "com.idraak.quantum.action.INTERRUPT_SPEECH"
        private const val CHANNEL_ID = "idraak_background_voice"

        /** Background microphone capture is allowed only while its ongoing notification can be shown. */
        fun canShowForegroundNotification(context: Context): Boolean {
            return try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return false
                val permissionGranted = Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
                permissionGranted &&
                    manager.areNotificationsEnabled() &&
                    manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
            } catch (_: Exception) {
                false
            }
        }
        private const val NOTIFICATION_ID = 7301
        private const val OWNER_NOTICE_NOTIFICATION_ID = 7302
        private const val OWNER_NOTICE_CHANNEL_ID = "idraak_owner_voice_notice"
        private const val OWNER_NOTICE_COOLDOWN_MS = 15_000L
        private const val CHALLENGE_TTS_TIMEOUT_SECONDS = 10L
        private const val SAMPLE_RATE = 16000
    }
}
