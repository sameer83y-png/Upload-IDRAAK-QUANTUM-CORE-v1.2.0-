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

Accessibility remains the structured UI/action channel. MediaProjection provides pixel frames and a bundled on-device ML Kit OCR pass. The latest OCR result is available in memory through `ScreenTextStore.latestText()` and is cleared when capture stops. The bundled recognizer covers Latin-script text only; it does not provide pixel-based Urdu/Arabic OCR. Urdu/Arabic labels exposed by an app through Accessibility can still be read.

Explicit voice requests such as “اسکرین پر کیا ہے؟” / “what is on screen?” combine Accessibility labels, control roles and current OCR text through `ScreenContextProvider`; the result returns through the existing Urdu voice pipeline. The system does not silently analyze every command. Accessibility can identify labeled buttons/images, but unlabeled icons are not semantically classified. No OCR text or screenshot is uploaded or written to disk. No vision-language model is integrated, so icon meaning, charts and general screen intent are not inferred.

## Platform requirements

- Minimum supported API: 26 (Android 8.0).
- Android 9 / API 28: uses the legacy foreground-service start path and system MediaProjection consent.
- Android 10+: foreground service is declared as mediaProjection.
- Android 14+: each capture session uses a fresh system consent result; tokens are not reused.
- Android 13+: notification permission is requested before capture so the ongoing privacy notification can be shown.
