package com.idraak.quantum.core

/** Separates progress announcements from the final reply that resumes listening. */
internal object VoiceUtterancePolicy {
    private const val PROGRESS_UTTERANCE_ID = "idraak-execution-progress"

    fun shouldResumeListening(utteranceId: String?): Boolean =
        utteranceId != PROGRESS_UTTERANCE_ID
}
