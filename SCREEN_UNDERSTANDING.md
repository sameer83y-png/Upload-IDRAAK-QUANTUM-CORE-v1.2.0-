# Idraak Live Screen Capture

This adds the Android MediaProjection consent flow and a user-started foreground capture service.

## User flow

1. Open Idraak Settings → Screen Understanding.
2. Start Live Screen Understanding.
3. On Android 13+, grant notification permission if needed.
4. Approve Android's system screen-capture prompt.
5. Idraak shows an ongoing notification with a Stop action.
6. Stop from that notification or from Idraak Settings. Android can revoke the projection at any time.

Consent is session-scoped. Idraak does not persist the MediaProjection result token, restart capture after reboot, or start capture from Accessibility events.

## Frame handling

Frames are sampled in memory at roughly one frame per second, downscaled to a maximum 1280-pixel long edge, and exposed to on-device components through ScreenFrameStore.copyLatestFrame(). The caller owns and must recycle the returned Bitmap. Frames are cleared when capture stops. No screenshot file is written and this code does not upload screenshots to Firebase or another server.

Accessibility remains the structured UI/action channel. MediaProjection provides pixel frames and two on-device OCR paths: bundled ML Kit for Latin script, plus Tesseract 5.5.1 with the official `urd` and `ara` `tessdata_fast` models for Urdu/Arabic script. The RTL models are downloaded from the official Tesseract model repository only after the user starts a capture session, stored in the app-private files directory, and reused offline after download. A first-time download therefore needs internet; screenshots and recognized screen content are never uploaded. RTL OCR is rate-limited to reduce CPU/memory load and results below a conservative confidence threshold are discarded. The latest OCR text is available in memory through `ScreenTextStore.latestText()` and is cleared when capture stops. If the models cannot be downloaded or initialized, Latin OCR and Accessibility continue to work.

For unlabeled, visible image controls, Accessibility supplies bounded screen coordinates. Idraak crops only those controls from the already-consented in-memory frame and runs the quantized MobileCLIP-S0 image encoder locally. The matching MobileCLIP-S0 text encoder and byte-level BPE tokenizer compare each crop with 20 fixed icon-category descriptions (phone, chat, camera, gallery, browser, maps, settings, video, music, email, calendar, clock, contacts, files, calculator, social, Wi-Fi, Bluetooth, battery, and security). Model artifacts are downloaded once when Accessibility first exposes eligible unlabeled image controls during a user-consented capture session, from the Xenova Transformers.js conversion of Apple MobileCLIP-S0: approximately 11.8 MB image encoder, 42.8 MB text encoder, and 2.22 MB tokenizer. The two ONNX model files are SHA-256 verified before installation. First use needs internet; subsequent inference is local/offline. The result is a tentative category, not guaranteed app-brand identification. Recognition is limited to visible unlabeled ImageView/ImageButton controls exposed by Accessibility; it is not general-purpose visual reasoning.

Explicit voice requests such as “اسکرین پر کیا ہے؟” / “what is on screen?” combine Accessibility labels, control roles and current OCR text through `ScreenContextProvider`; the result returns through the existing Urdu voice pipeline. The system does not silently analyze every command. Accessibility can identify labeled controls and locate eligible unlabeled image controls. MobileCLIP-S0 supplies tentative icon-category matches; it does not identify every app brand and does not understand charts, arbitrary images, or general screen intent. No OCR text, icon crop, or screenshot is uploaded or written to disk. The model runs through ONNX Runtime Android 1.22.0 on CPU with two intra-op threads and is rate-limited to one scan every twelve seconds. It waits when Android reports low memory or less than 256 MB available, rather than forcing model allocation. ONNX Runtime 1.22.0 is selected for Android 16 KB page-size alignment compatibility. Model and tokenizer artifacts remain in app-private storage.

## Platform requirements

- Minimum supported API: 26 (Android 8.0).
- Android 9 / API 28: uses the legacy foreground-service start path and system MediaProjection consent.
- Android 10+: foreground service is declared as mediaProjection.
- Android 14+: each capture session uses a fresh system consent result; tokens are not reused.
- Android 13+: notification permission is requested before capture so the ongoing privacy notification can be shown.


## Model attribution and constraints

- OCR: Tesseract4Android 4.9.0 (Tesseract 5.5.1) and the official Tesseract `tessdata_fast` `urd` / `ara` language data.
- Icon categories: Apple MobileCLIP-S0 architecture, using the Xenova `mobileclip_s0` ONNX conversion for Transformers.js. Model files are not bundled into the APK; they are downloaded when an eligible unlabeled icon is first encountered during explicit screen capture and verified by SHA-256. The Hugging Face model metadata declares its license as `other`; check the upstream `LICENSE` and Apple's MobileCLIP terms before redistribution or commercial use.
- The icon classifier compares a fixed list of English category prompts. It can return no result when confidence is low. It must be described as a possible category, not a verified app identity or a guaranteed interpretation.
- First-time model downloads require an internet connection. After installation, OCR and icon inference run on-device without network access.
