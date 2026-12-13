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
- **Voice identity foundation:** Owner and Family profiles are encrypted with
  Android Keystore AES-GCM; enrollment stores embeddings rather than raw samples;
  command authorization fails closed when verification is unavailable. Family
  identity is currently checked after wake phrase/command capture, not at phone
  pickup/unlock.
- **Updater verification:** The updater checks the release asset SHA-256, package
  identity, and installed signing-certificate identity before offering installation.
  It now requires the exact universal release APK asset name, a valid published
  asset size, and an HTTPS GitHub release-download URL.
- **Release signing:** Gradle reads the release keystore only from owner-managed
  environment secrets. Release APK/AAB packaging now fails closed when those
  signing secrets are absent. No keystore or signing secret is stored in Git.

## Not honestly certifiable as complete from source review alone

- **Full-duplex listening / barge-in:** The current voice service serializes microphone
  capture and speech playback. It resumes capture after TTS completion. It does not
  yet provide continuous echo-cancelled microphone capture during TTS or reliable
  interruption. A correct implementation needs a coordinated capture/playback
  pipeline with acoustic echo cancellation, voice activity detection, and device
  validation; simply opening a second recorder risks hearing Idraak's own speech.
- **Pickup-time Family identification:** Android does not provide an unrestricted
  "phone picked up" event that authorizes silent microphone recording. Background
  microphone starts are restricted on modern Android versions. This must remain
  consent-based; an unlock/pickup signal alone cannot authenticate a speaker.
- **Voice calibration and replay resistance:** The current verifier uses a fixed
  cosine-similarity threshold and speech-energy gate. These are not device-calibrated
  and are not anti-spoof/liveness detection. A voice embedding alone cannot reliably
  reject a recording replay. Do not use voice match as a replacement for Android
  device credentials or biometric confirmation for sensitive actions.
- **Official update availability:** The updater is source-ready to verify an official
  release, but no signed release APK can be created or verified without the owner's
  release keystore secrets and a published release asset signed by that same key.

## Build and test status

No Gradle build, unit tests, GitHub Actions, release signing, or phone test was run
for this change batch, as explicitly requested. Therefore Kotlin/Gradle compilation,
MediaProjection runtime behavior, audio concurrency, model performance, and actual
signer continuity are not certified. The remaining items above are platform,
security, or real-device validation work—not silently marked complete.
