package com.idraak.quantum.core

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import com.idraak.quantum.IdraakDiagnostics
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Speech-onset monitor used only while Idraak is speaking.
 *
 * Automatic barge-in is enabled only when the device exposes a working Android
 * AcousticEchoCanceler. Without AEC the monitor stays off, because raw microphone
 * capture during TTS can mistake Idraak's own voice for a user command.
 */
internal class VoiceBargeInMonitor(
    context: Context,
    private val onSpeech: (FloatArray) -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var worker: Thread? = null

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        cancelled.set(false)
        var createdRecorder: AudioRecord? = null
        var createdCanceler: AcousticEchoCanceler? = null
        try {
            if (!AcousticEchoCanceler.isAvailable()) {
                running.set(false)
                IdraakDiagnostics.recordEvent(appContext, "voice_barge_in_disabled_aec_unavailable")
                return false
            }
            val minimum = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minimum <= 0) throw IllegalStateException("Microphone buffer is unavailable.")
            createdRecorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimum * 2, FRAME_SAMPLES * 4)
            )
            check(createdRecorder.state == AudioRecord.STATE_INITIALIZED) {
                "Barge-in microphone could not be initialized."
            }
            createdCanceler = AcousticEchoCanceler.create(createdRecorder.audioSessionId)
                ?: throw IllegalStateException("Acoustic echo cancellation could not be created.")
            check(createdCanceler.setEnabled(true) == AudioEffect.SUCCESS && createdCanceler.enabled) {
                "Acoustic echo cancellation could not be enabled."
            }
            createdRecorder.startRecording()
            check(createdRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "Barge-in microphone did not enter recording state."
            }
            recorder = createdRecorder
            echoCanceler = createdCanceler
            val activeRecorder = createdRecorder
            worker = Thread({ monitor(activeRecorder) }, "idraak-barge-in").apply { start() }
            IdraakDiagnostics.recordEvent(appContext, "voice_barge_in_monitor_started")
            return true
        } catch (error: Exception) {
            cancelled.set(true)
            running.set(false)
            if (recorder === createdRecorder) recorder = null
            if (echoCanceler === createdCanceler) echoCanceler = null
            worker = null
            try { createdRecorder?.stop() } catch (_: Exception) { }
            try { createdRecorder?.release() } catch (_: Exception) { }
            try { createdCanceler?.release() } catch (_: Exception) { }
            IdraakDiagnostics.recordNonFatal(appContext, "voice.barge_in_start", error)
            return false
        }
    }

    private fun monitor(activeRecorder: AudioRecord) {
        val frame = ShortArray(FRAME_SAMPLES)
        val collected = FloatArray(SAMPLE_RATE * MAX_CAPTURE_SECONDS)
        var total = 0
        var voiceStart = -1
        var consecutiveVoicedFrames = 0
        var trailingFrames = 0
        var detected = false
        try {
            while (running.get() && total + frame.size <= collected.size) {
                val count = activeRecorder.read(frame, 0, frame.size)
                if (count <= 0) break
                var energy = 0.0
                for (index in 0 until count) {
                    val sample = frame[index].toFloat() / 32768.0f
                    collected[total + index] = sample
                    energy += sample.toDouble() * sample.toDouble()
                }
                val rms = sqrt(energy / count)
                if (!detected) {
                    if (rms >= SPEECH_RMS_THRESHOLD) {
                        if (voiceStart < 0) voiceStart = total
                        consecutiveVoicedFrames++
                        if (consecutiveVoicedFrames >= REQUIRED_VOICED_FRAMES) {
                            detected = true
                            trailingFrames = 0
                            IdraakDiagnostics.recordEvent(appContext, "voice_barge_in_speech_detected")
                        }
                    } else {
                        voiceStart = -1
                        consecutiveVoicedFrames = 0
                    }
                } else {
                    trailingFrames++
                    if (trailingFrames >= TRAILING_FRAMES) {
                        total += count
                        break
                    }
                }
                total += count
            }
        } catch (error: Exception) {
            if (running.get()) {
                IdraakDiagnostics.recordNonFatal(appContext, "voice.barge_in_capture", error)
            }
        } finally {
            releaseAudio()
        }

        if (detected && !cancelled.get()) {
            val start = (voiceStart - FRAME_SAMPLES).coerceAtLeast(0)
            val end = total.coerceAtMost(collected.size)
            if (end - start >= MIN_TRIGGER_SAMPLES) {
                try {
                    onSpeech(collected.copyOfRange(start, end))
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(appContext, "voice.barge_in_callback", error)
                }
            }
        }
    }

    fun stop() {
        cancelled.set(true)
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) { }
        // The monitor thread owns final release; this call only unblocks AudioRecord.read().
    }

    private fun releaseAudio() {
        running.set(false)
        val activeRecorder = recorder
        recorder = null
        try { activeRecorder?.stop() } catch (_: Exception) { }
        try { activeRecorder?.release() } catch (_: Exception) { }
        val activeCanceler = echoCanceler
        echoCanceler = null
        try { activeCanceler?.release() } catch (_: Exception) { }
        worker = null
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = SAMPLE_RATE / 10
        private const val MAX_CAPTURE_SECONDS = 3
        private const val SPEECH_RMS_THRESHOLD = 0.025
        private const val REQUIRED_VOICED_FRAMES = 5
        private const val TRAILING_FRAMES = 5
        private const val MIN_TRIGGER_SAMPLES = SAMPLE_RATE / 2
    }
}
