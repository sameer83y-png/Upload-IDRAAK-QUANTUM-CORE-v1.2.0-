package com.idraak.quantum.core

import android.content.Context
import android.media.audiofx.AudioEffect
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import com.idraak.quantum.IdraakDiagnostics
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Best-effort Android audio processing for a single AudioRecord session.
 *
 * Unsupported effects and device-specific failures are non-fatal: voice capture must
 * continue with the raw microphone stream rather than fail because an AudioFX is absent.
 */
internal class VoiceAudioEffects private constructor(
    private val effects: List<AudioEffect>,
    private val context: Context,
    private val component: String
) {
    private val released = AtomicBoolean(false)

    fun release() {
        if (!released.compareAndSet(false, true)) return
        effects.asReversed().forEach { effect ->
            try {
                effect.release()
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(
                    context,
                    "$component.audio_effect_cleanup",
                    error
                )
            }
        }
    }

    companion object {
        fun attach(context: Context, audioSessionId: Int, component: String): VoiceAudioEffects {
            val appContext = context.applicationContext
            val attached = ArrayList<AudioEffect>(3)

            fun attachEffect(
                name: String,
                available: () -> Boolean,
                create: () -> AudioEffect?
            ) {
                var candidate: AudioEffect? = null
                try {
                    if (!available()) return
                    val created = create() ?: return
                    candidate = created
                    val status = created.setEnabled(true)
                    if (status == AudioEffect.SUCCESS) {
                        attached.add(created)
                        candidate = null // Ownership transferred to the returned wrapper.
                    } else {
                        created.release()
                        candidate = null
                        IdraakDiagnostics.recordNonFatal(
                            appContext,
                            "$component.$name",
                            IllegalStateException("Audio effect could not be enabled (status=$status).")
                        )
                    }
                } catch (error: Exception) {
                    // setEnabled() can throw after the native effect was created. Release
                    // that partially initialized handle instead of leaking an audio session.
                    try { candidate?.release() } catch (_: Exception) { }
                    IdraakDiagnostics.recordNonFatal(appContext, "$component.$name", error)
                }
            }

            attachEffect(
                "noise_suppressor",
                { NoiseSuppressor.isAvailable() },
                { NoiseSuppressor.create(audioSessionId) }
            )
            attachEffect(
                "echo_canceler",
                { AcousticEchoCanceler.isAvailable() },
                { AcousticEchoCanceler.create(audioSessionId) }
            )
            attachEffect(
                "automatic_gain_control",
                { AutomaticGainControl.isAvailable() },
                { AutomaticGainControl.create(audioSessionId) }
            )

            if (attached.isNotEmpty()) {
                IdraakDiagnostics.recordEvent(appContext, "voice_audio_effects_attached")
            }
            return VoiceAudioEffects(attached, appContext, component)
        }
    }
}
