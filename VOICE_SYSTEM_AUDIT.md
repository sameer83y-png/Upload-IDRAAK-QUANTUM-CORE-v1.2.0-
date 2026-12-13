# Idraak voice and screen system audit

Scope: source-level review of the non-Firebase items requested for the
`feature/voice-first-home-launcher` branch. Firebase configuration, remote
diagnostics, and Gmail reporting are explicitly out of scope and were not changed.

## Verified present in source

- **MediaProjection:** `ScreenCaptureConsentActivity` requests Android's one-session
  screen-capture consent, requires a visible notification, and hands the result to
  `ScreenCaptureService`. The service uses a foreground media-projection service,
  publishes local frames to OCR/icon analysis, and stops on projection revocation.
  Capture data is cleared on stop. This is implemented in source; real-device
  permission/revocation/restart testing remains unverified.
- **Urdu speech:** `OfflineUrduNeuralTts` downloads a pinned Urdu Piper/Sherpa model
  after explicit user action, validates archive size and SHA-256, installs atomically,
  and generates audio locally. The service uses the neural model only after it is
  prepared and retains Urdu device-TTS fallback. Actual Vivo 1902 playback and
  phonemizer/native compatibility remain unverified.
- **Voice identity and enrollment calibration:** Owner and Family profiles are
  encrypted with Android Keystore AES-GCM; enrollment stores embeddings rather than
  raw samples. Owner and Family enrollment compare all three independent samples,
  reject inconsistent enrollment, and store bounded per-profile match thresholds.
  Owner profile format v2 remains backward-compatible with v1; Family profile format
  v3 reads v1/v2 profiles using the legacy default threshold. These are
  enrollment-consistency thresholds, not acoustic/device calibration or proof of
  liveness.
- **Unlock-time Family identification:** While the user has explicitly enabled the
  ongoing foreground microphone service, a dynamic `ACTION_USER_PRESENT` receiver
  hands off the existing wake-word recorder after unlock. The worker releases that
  recorder before prompting a fresh spoken challenge and capturing the speaker sample.
  Owner/Family matching then occurs before command transcription. This does not start
  a microphone silently or start a new microphone service from the background; if
  background listening is off, unlock causes no capture.
- **Automatic barge-in and speech interruption:** During device or neural TTS, a
  second short-lived microphone monitor runs only if Android exposes an available,
  enabled AcousticEchoCanceler. It applies a speech-onset threshold, preserves a short
  pre-roll, stops playback, releases the monitor recorder, and only then transfers
  the audio to command capture. Devices without usable AEC retain the explicit
  notification Interrupt speech action; raw un-cancelled monitoring is deliberately
  not enabled. The command is transcribed after TTS stops, so this is automatic
  barge-in detection/handoff rather than continuous full-duplex transcription.
  Interrupted command-capture handoff is serialized and stale callbacks are ignored.
- **Updater verification:** The updater checks the release asset SHA-256, package
  identity, and installed signing-certificate identity before offering installation.
  It now requires the exact universal release APK asset name, a valid published
  asset size, and an HTTPS GitHub release-download URL.
- **Release signing:** Gradle reads the release keystore only from owner-managed
  environment secrets. Release APK/AAB packaging now fails closed when those
  signing secrets are absent. No keystore or signing secret is stored in Git.

## Not honestly certifiable as complete from source review alone

- **Full-duplex listening / automatic barge-in:** Explicit user-triggered
  interruption is implemented through the foreground notification. The service
  still serializes normal microphone capture and speech playback; it does not yet
  monitor speech onset continuously during TTS. Automatic barge-in remains
  unimplemented until an echo-cancelled VAD pipeline can be tuned and validated
  against the device speaker/microphone path. Starting a second raw recorder without
  that validation risks treating Idraak's own speech as a command.
- **Pickup-time Family identification:** Android does not provide an unrestricted
  "phone picked up" event that authorizes silent microphone recording. Background
  microphone starts are restricted on modern Android versions. This must remain
  consent-based; an unlock/pickup signal alone cannot authenticate a speaker.
- **Replay resistance and device calibration:** Owner enrollment now derives a
  bounded threshold from the consistency of its three samples, but this does not
  measure microphone acoustics, ambient noise, or false-accept/false-reject rates.
  The speaker model still has no certified anti-spoof/liveness detector. A voice
  embedding alone cannot reliably reject a recording replay. Do not use voice match
  as a replacement for Android device credentials or biometric confirmation for
  sensitive actions. Real-device calibration and attack testing remain mandatory.
- **Official update availability:** The updater is source-ready to verify an official
  release, but no signed release APK can be created or verified without the owner's
  release keystore secrets and a published release asset signed by that same key.

## Build and test status

No Gradle build, unit tests, GitHub Actions, release signing, or phone test was run
for this change batch, as explicitly requested. Therefore Kotlin/Gradle compilation,
MediaProjection runtime behavior, audio concurrency, model performance, and actual
signer continuity are not certified. The remaining items above are platform,
security, or real-device validation work—not silently marked complete.
