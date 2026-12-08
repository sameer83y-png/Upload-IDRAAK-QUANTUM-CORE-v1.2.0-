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
                try {
                    if (!available()) return
                    val effect = create() ?: return
                    val status = effect.setEnabled(true)
                    if (status == AudioEffect.SUCCESS) {
                        attached.add(effect)
                    } else {
                        effect.release()
                        IdraakDiagnostics.recordNonFatal(
                            appContext,
                            "$component.$name",
                            IllegalStateException("Audio effect could not be enabled (status=$status).")
                        )
                    }
                } catch (error: Exception) {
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
