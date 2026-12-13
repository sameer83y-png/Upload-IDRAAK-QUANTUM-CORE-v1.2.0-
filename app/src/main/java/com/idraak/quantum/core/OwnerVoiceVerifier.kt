package com.idraak.quantum.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlin.math.sqrt

/**
 * Offline speaker verification. The model and encrypted owner profile stay on-device.
 * Voice matching is a probabilistic gate, not a replacement for device authentication.
 */
internal enum class OwnerVoiceVerificationResult {
    MATCH,
    MISMATCH,
    INSUFFICIENT_AUDIO,
    UNAVAILABLE
}

internal class OwnerVoiceVerifier(context: Context) {
    private val appContext = context.applicationContext
    private val modelManager = OwnerVoiceModelManager(appContext)
    private val profileStore = OwnerVoiceProfileStore(appContext)
    private val familyProfileStore = FamilyVoiceProfileStore(appContext)
    @Volatile private var extractor: SpeakerEmbeddingExtractor? = null
    @Volatile private var released = false

    @Synchronized
    fun prepare() {
        check(!released) { "Owner voice verifier has been released." }
        if (extractor != null) return
        val model = modelManager.prepare()
        check(!released) { "Owner voice verifier has been released." }
        val config = SpeakerEmbeddingExtractorConfig(
            model = model.absolutePath,
            numThreads = 2,
            debug = false,
            provider = "cpu"
        )
        extractor = SpeakerEmbeddingExtractor(config = config)
        require(extractor?.dim() == OwnerVoiceProfileStore.EMBEDDING_DIMENSION) {
            "Owner voice model returned an unexpected embedding size."
        }
    }

    fun isEnrolled(): Boolean = profileStore.hasProfile()

    /** Save a consenting family member's voice embedding; original audio is discarded. */
    @Synchronized
    fun enrollFamilyMember(
        memberId: String,
        displayName: String,
        relationship: String,
        samples: List<FloatArray>
    ) {
        check(!released) { "Owner voice verifier has been released." }
        require(memberId.isNotBlank() && memberId.length <= 64)
        require(displayName.trim().length in 1..48)
        require(relationship.trim().length in 1..32)
        require(samples.size >= REQUIRED_ENROLLMENT_SAMPLES) {
            "Record all three family voice samples before saving."
        }
        require(samples.all { it.size >= MIN_VERIFICATION_SAMPLES && hasSufficientSpeech(it) }) {
            "Each family enrollment sample must contain clear speech."
        }
        prepare()
        val vectors = samples.map { computeEmbedding(it) }
        val pairwiseSimilarities = buildList {
            for (first in vectors.indices) {
                for (second in first + 1 until vectors.size) {
                    add(cosineSimilarity(vectors[first], vectors[second]))
                }
            }
        }
        val minimumConsistency = pairwiseSimilarities.minOrNull()
            ?: throw IllegalStateException("Family voice calibration could not be calculated.")
        require(minimumConsistency >= MIN_ENROLLMENT_CONSISTENCY) {
            "تینوں Family آواز کے نمونے ایک دوسرے سے مطابقت نہیں رکھتے۔ پرسکون جگہ پر دوبارہ نمونے ریکارڈ کریں۔"
        }
        val averaged = FloatArray(OwnerVoiceProfileStore.EMBEDDING_DIMENSION)
        vectors.forEach { vector ->
            for (i in averaged.indices) averaged[i] += vector[i] / vectors.size
        }
        val calibratedThreshold = (minimumConsistency - CALIBRATION_MARGIN)
            .coerceIn(MIN_FAMILY_CALIBRATED_THRESHOLD, MAX_FAMILY_CALIBRATED_THRESHOLD)
        familyProfileStore.save(
            FamilyVoiceMember(
                memberId, displayName.trim(), relationship.trim(),
                normalize(averaged), matchThreshold = calibratedThreshold
            )
        )
    }

    /** Identify a registered family speaker without exposing or storing the captured audio. */
    @Synchronized
    fun identifyFamilyMember(samples: FloatArray): FamilyVoiceMember? {
        if (released || samples.size < MIN_VERIFICATION_SAMPLES || !hasSufficientSpeech(samples)) return null
        val members = try { familyProfileStore.loadAll() } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(appContext, "voice.family_profile_read", error)
            return null
        }
        if (members.isEmpty()) return null
        return try {
            prepare()
            val candidate = computeEmbedding(samples)
            val ranked = members.map { it to cosineSimilarity(it.embedding, candidate) }
                .sortedByDescending { it.second }
            val best = ranked.firstOrNull() ?: return null
            val runnerUp = ranked.getOrNull(1)?.second ?: -1f
            if (best.second >= best.first.matchThreshold && best.second - runnerUp >= FAMILY_MATCH_MARGIN) {
                best.first.copy(embedding = FloatArray(0))
            } else null
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(appContext, "voice.family_verification", error)
            null
        }
    }

    fun familyMembers(): List<FamilyVoiceMember> =
        familyProfileStore.loadAll().map { it.copy(embedding = FloatArray(0)) }

    fun updateFamilyMemberPermissions(memberId: String, permissions: FamilyVoicePermissions): Boolean =
        familyProfileStore.updatePermissions(memberId, permissions)

    fun removeFamilyMember(memberId: String): Boolean = familyProfileStore.remove(memberId)

    @Synchronized
    fun enroll(samples: List<FloatArray>) {
        check(!released) { "Owner voice verifier has been released." }
        require(samples.size >= REQUIRED_ENROLLMENT_SAMPLES) {
            "Record all three voice samples before saving."
        }
        require(samples.all { it.size >= MIN_VERIFICATION_SAMPLES && hasSufficientSpeech(it) }) {
            "Each enrollment sample must contain at least half a second of clear speech."
        }
        prepare()
        val vectors = samples.map { computeEmbedding(it) }
        // Compare the three independently recorded enrollment samples. A large spread
        // means the enrollment is inconsistent (noise, another speaker, or poor capture);
        // do not silently create a weak profile from it.
        val pairwiseSimilarities = buildList {
            for (first in vectors.indices) {
                for (second in first + 1 until vectors.size) {
                    add(cosineSimilarity(vectors[first], vectors[second]))
                }
            }
        }
        val minimumConsistency = pairwiseSimilarities.minOrNull()
            ?: throw IllegalStateException("Owner voice calibration could not be calculated.")
        require(minimumConsistency >= MIN_ENROLLMENT_CONSISTENCY) {
            "تینوں آواز کے نمونے ایک دوسرے سے کافی مطابقت نہیں رکھتے۔ پرسکون جگہ پر دوبارہ تین نمونے ریکارڈ کریں۔"
        }
        val averaged = FloatArray(OwnerVoiceProfileStore.EMBEDDING_DIMENSION)
        vectors.forEach { vector ->
            for (i in averaged.indices) averaged[i] += vector[i] / vectors.size
        }
        // Keep a safety margin below the weakest enrollment-to-enrollment similarity.
        // The bounded threshold is device/user-specific, not a claim of liveness detection.
        val calibratedThreshold = (minimumConsistency - CALIBRATION_MARGIN)
            .coerceIn(MIN_CALIBRATED_THRESHOLD, MAX_CALIBRATED_THRESHOLD)
        profileStore.save(normalize(averaged), calibratedThreshold)
    }

    @Synchronized
    fun verify(samples: FloatArray): Boolean =
        verifyDetailed(samples) == OwnerVoiceVerificationResult.MATCH

    /**
     * Keep speaker mismatch separate from unusable audio and technical failures.
     * Every result except MATCH must fail closed and must never authorize a command.
     */
    @Synchronized
    fun verifyDetailed(samples: FloatArray): OwnerVoiceVerificationResult {
        if (released) return OwnerVoiceVerificationResult.UNAVAILABLE

        val saved = try {
            profileStore.loadCalibrated()
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "voice.owner_profile_read", error
            )
            return OwnerVoiceVerificationResult.UNAVAILABLE
        } ?: return OwnerVoiceVerificationResult.UNAVAILABLE

        if (samples.size < MIN_VERIFICATION_SAMPLES || !hasSufficientSpeech(samples)) {
            return OwnerVoiceVerificationResult.INSUFFICIENT_AUDIO
        }

        return try {
            prepare()
            val candidate = computeEmbedding(samples)
            if (cosineSimilarity(saved.embedding, candidate) >= saved.matchThreshold) {
                OwnerVoiceVerificationResult.MATCH
            } else {
                OwnerVoiceVerificationResult.MISMATCH
            }
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "voice.owner_model_verification", error
            )
            OwnerVoiceVerificationResult.UNAVAILABLE
        }
    }

    fun release() {
        released = true
        synchronized(this) {
            val active = extractor
            extractor = null
            try { active?.release() } catch (_: Exception) { }
        }
    }

    private fun computeEmbedding(samples: FloatArray): FloatArray {
        require(samples.size >= MIN_VERIFICATION_SAMPLES) {
            "Voice sample is too short. Speak for at least two seconds."
        }
        val active = extractor ?: throw IllegalStateException("Owner voice model is not ready.")
        val stream = active.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            check(active.isReady(stream)) { "Speaker model could not process this voice sample." }
            return normalize(active.compute(stream))
        } finally {
            stream.release()
        }
    }

    private fun normalize(values: FloatArray): FloatArray {
        require(values.size == OwnerVoiceProfileStore.EMBEDDING_DIMENSION)
        val norm = sqrt(values.sumOf { it.toDouble() * it.toDouble() }).toFloat()
        require(norm > 0f && norm.isFinite()) { "Invalid speaker embedding." }
        return FloatArray(values.size) { values[it] / norm }
    }

    private fun cosineSimilarity(first: FloatArray, second: FloatArray): Float {
        if (first.size != second.size || first.isEmpty()) return -1f
        var dot = 0.0
        for (i in first.indices) dot += first[i].toDouble() * second[i].toDouble()
        return dot.toFloat()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val REQUIRED_ENROLLMENT_SAMPLES = 3
        private const val ENROLLMENT_DURATION_MS = 4_000
        private const val VERIFICATION_DURATION_MS = 2_500
        private const val CHALLENGE_DURATION_MS = 5_000
        private const val MIN_VERIFICATION_SAMPLES = SAMPLE_RATE * 2
        private const val MATCH_THRESHOLD = 0.6f
        private const val MIN_ENROLLMENT_CONSISTENCY = 0.65f
        private const val CALIBRATION_MARGIN = 0.05f
        private const val MIN_FAMILY_CALIBRATED_THRESHOLD = 0.50f
        private const val MAX_FAMILY_CALIBRATED_THRESHOLD = 0.80f
        private const val MIN_CALIBRATED_THRESHOLD = 0.55f
        private const val MAX_CALIBRATED_THRESHOLD = 0.80f
        private const val FAMILY_MATCH_MARGIN = 0.05f
        private const val SPEECH_RMS_THRESHOLD = 0.012

        fun captureEnrollmentSample(context: Context): FloatArray =
            captureSamples(context, ENROLLMENT_DURATION_MS)

        fun captureVerificationSample(context: Context): FloatArray =
            captureSamples(context, VERIFICATION_DURATION_MS)

        fun captureChallengeSample(context: Context): FloatArray =
            captureSamples(context, CHALLENGE_DURATION_MS)

        private fun hasSufficientSpeech(samples: FloatArray): Boolean {
            val frameSize = SAMPLE_RATE / 10
            var voicedFrames = 0
            var offset = 0
            while (offset < samples.size) {
                val count = minOf(frameSize, samples.size - offset)
                var energy = 0.0
                for (i in offset until offset + count) {
                    val value = samples[i].toDouble()
                    energy += value * value
                }
                if (sqrt(energy / count) >= SPEECH_RMS_THRESHOLD) voicedFrames++
                offset += count
            }
            return voicedFrames >= 5
        }

        private fun captureSamples(context: Context, durationMs: Int): FloatArray {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) != PackageManager.PERMISSION_GRANTED
            ) throw SecurityException("Microphone permission is required for owner voice verification.")

            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            require(minBuffer > 0) { "Microphone is unavailable." }

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, SAMPLE_RATE)
            )
            check(recorder.state == AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                "Microphone could not be initialized."
            }

            val audioEffects = VoiceAudioEffects.attach(
                context.applicationContext,
                recorder.audioSessionId,
                "voice.owner_sample"
            )
            val targetSamples = SAMPLE_RATE * durationMs / 1000
            val collected = FloatArray(targetSamples)
            val buffer = ShortArray(SAMPLE_RATE / 10)
            var offset = 0
            try {
                recorder.startRecording()
                while (offset < targetSamples) {
                    val count = recorder.read(buffer, 0, minOf(buffer.size, targetSamples - offset))
                    check(count > 0) { "Could not read the microphone sample." }
                    var energy = 0.0
                    for (i in 0 until count) {
                        val value = buffer[i].toFloat() / 32768f
                        collected[offset + i] = value
                        energy += value * value
                    }
                    offset += count
                }
            } finally {
                audioEffects.release()
                try { recorder.stop() } catch (_: Exception) { }
                recorder.release()
            }
            return collected
        }
    }
}
