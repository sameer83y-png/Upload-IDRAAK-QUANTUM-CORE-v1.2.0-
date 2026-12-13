# Idraak Quantum Core

An offline-first Android assistant foundation with Urdu-first command handling, local memory, Android actions, reminders, and a customizable dashboard.

## App capabilities
- Futuristic, text-free Idraak home launcher with eight saved color themes, draggable Settings and App Drawer shortcuts, and user-pinned app shortcuts.
- Opens common installed apps: YouTube, Chrome, ChatGPT, Gemini, WhatsApp, Instagram, Facebook, Telegram, Maps, and Gmail.
- Background wake-word listening is opt-in and can be stopped from its persistent notification. While enabled, it holds a partial CPU wake lock to keep local detection running with the screen off; this uses extra battery. App Lock pauses it while the UI is locked so Owner Voice can use the microphone, then it resumes after Owner unlocks unless the user explicitly stopped listening. On Android 14+, the OS blocks microphone foreground services from auto-starting in a boot receiver, so open Idraak after reboot to resume listening.
- Opens phone, Wi-Fi, Bluetooth, display, sound, and battery settings.
- Searches YouTube and Google from Urdu or English commands.
- Opens the dialer for a supplied number; the user reviews and places the call.
- Shares text through Android's generic chooser, or opens a connected compatible app's share flow; the user reviews and sends the message.
- Sets clock alarms by sending the time to the installed Clock app.
- Schedules local reminder notifications. Supported reminders are persisted and restored after device reboot.
- Raises, lowers, or mutes media volume through Android audio controls.
- Local SQLite memory supports explicit save, list, search, exact deletion, and correction history.
- Spoken output is Urdu-only. It requires an installed Urdu device TTS voice; Idraak does not switch spoken replies to English when Urdu TTS is unavailable.
- An optional generic offline Urdu neural voice can be downloaded and selected from Settings. It is not a clone of the device owner's voice.

## Example commands
- `یوٹیوب کھولو`
- `یوٹیوب پر آج کی ٹیک خبریں تلاش کرو`
- `وائی فائی سیٹنگز کھولو`
- `آواز بڑھاؤ`, `آواز کم کرو`, `آواز خاموش کرو`
- `الارم 19:30 لگاؤ`
- `مجھے 10 منٹ بعد پانی پینا یاد دلانا`
- `remind me to drink water in 10 minutes`
- `یہ پیغام بھیجو میں راستے میں ہوں`
- `call +911234567890` — opens the dialer; it does not place a call automatically.

## Local memory commands
- `remember that <fact>` — save a fact on this device.
- `what do you remember` — list saved memories.
- `search memory for <words>` — find matching entries.
- `forget memory <exact text>` — remove an exact entry.
- `correct memory: <old text> -> <corrected text>` — update an exact entry and record the correction.
- `show correction history` — review saved corrections.

Memory is stored locally and only changes through explicit commands. Do not save passwords, authentication codes, or other credentials.

## Voice input
- Urdu and Hindi command recognition use a multilingual Whisper tiny model through sherpa-onnx. Wake-phrase detection is a separate sherpa-onnx GigaSpeech English keyword-spotting model; recognition of an Urdu-accented wake phrase can vary.
- On first use, Idraak downloads the model archive (about 116 MB) while connected to the internet. After the model is installed, speech recognition runs locally without sending audio to a server or requiring an internet connection.
- The model is initialized for automatic language detection and can recognize Urdu and Hindi. Recognition speed and accuracy depend on the phone's processor, microphone, and speaking conditions.
- The voice engine uses Android AudioRecord and is designed for Android 8.0+ (API 26+). Microphone ownership is serialized: wake-word listening pauses during command capture and speech output, then resumes. Full-duplex/barge-in listening is not implemented.
- Urdu text-to-speech output depends on an installed Urdu TTS voice. If the device has no Urdu voice, foreground spoken replies remain unavailable rather than switching to English.

## Optional offline Urdu neural voice
Open Settings → Offline Urdu Neural Voice to download the optional model (about 21 MB) and preview it. Once installed, speech generation runs on the device without an online voice API. This is a generic Urdu voice, not a voice clone. The installed Android Urdu TTS voice remains available as the fallback.

## Diagnostics
Crash, non-fatal component, suspected UI-stall, and supported Android process-exit reports are stored in the app's private diagnostics folder. Exception messages are omitted from technical crash reports. Failed-command text remains in the local Failed Commands view and is included in a share only after the user explicitly chooses Share Diagnostic Summary. The Android Firebase diagnostics client and secure Cloud Function backend source are present, but remote delivery remains inactive until the correct `com.idraak.quantum` `google-services.json`, Anonymous Authentication, App Check (Play Integrity), Firestore, SMTP secrets and Cloud Function deployment are configured. Only technical crash/error/process-exit reports are eligible; failed-command text, conversations, contacts, notifications and local memories are excluded. The Diagnostics screen self-test is local-only and does not prove Firebase or Gmail delivery.

## Android boundaries
Android controls app visibility, microphone access, notifications, background execution, and third-party UI access. Idraak uses supported Android intents and permissions; it does not silently send messages, place calls, or bypass system security. Owner Voice matching is probabilistic and is not a substitute for the Android device PIN, pattern, or password. Reminder delivery can be delayed by Android battery-management policies, and notifications must be allowed.

## Build and verification
The GitHub Actions workflow uses JDK 17 and Gradle 8.9. It runs only after a manual workflow dispatch, assembles the debug APK, runs JVM command tests, and uploads the debug APK artifact. Tag pushes do not create signed builds or publish GitHub Releases.


## Live Screen Understanding

Idraak now includes an explicit Android MediaProjection consent flow and a user-started foreground screen-capture service. Captures are sampled in memory, exposed through `ScreenFrameStore.copyLatestFrame()`, and processed by bundled on-device Latin-script ML Kit OCR plus Tesseract Urdu/Arabic OCR (`urd+ara`). The first Urdu/Arabic model download occurs only after the user starts a screen-capture session; it requires internet once, then the official models remain in app-private storage for offline recognition. Urdu/Arabic OCR is rate-limited and confidence-filtered to reduce false text and device load. The latest recognized text is available through `ScreenTextStore.latestText()`. OCR text is privacy-filtered; frames and text are cleared when capture stops. Explicit voice requests to read or describe the screen combine OCR with UI labels and control roles exposed by Accessibility, then return the result through the Urdu voice response pipeline. If the first model download is unavailable, Latin OCR and Accessibility remain active. Unlabeled icons are not yet understood by a vision model: a lightweight, compatible MobileCLIP Android artifact (both encoders, tokenizer, and runtime) has not been validated, so Idraak does not claim AI icon interpretation. An ongoing notification provides a Stop action. Capture never starts from Accessibility events, is not resumed after reboot, and screenshots/OCR text are not written to disk or uploaded. See `SCREEN_UNDERSTANDING.md` for platform and privacy details.
