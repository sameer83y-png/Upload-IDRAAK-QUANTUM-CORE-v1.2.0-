package com.idraak.quantum.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.idraak.quantum.MainActivity
import com.idraak.quantum.IdraakDiagnostics
import java.util.concurrent.atomic.AtomicBoolean

/** User-started, session-scoped MediaProjection capture service. */
class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val stopping = AtomicBoolean(false)
    private val ocrInFlight = AtomicBoolean(false)
    private val rtlOcrInFlight = AtomicBoolean(false)
    private val iconAnalysisInFlight = AtomicBoolean(false)
    private var textRecognizer: TextRecognizer? = null
    @Volatile private var lastFrameAt = 0L
    @Volatile private var lastRtlOcrAt = 0L
    @Volatile private var lastIconAnalysisAt = 0L
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCapture(stopProjection = false)
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture()
                stopSelf(startId)
            }
            ACTION_START -> startCapture(intent)
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (projection != null || stopping.get()) return
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != android.app.Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return
        }

        try {
            if (!canShowForegroundNotification(this)) {
                throw SecurityException("The screen-capture privacy notification is disabled.")
            }
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("Android did not provide a screen-capture session.")
            projection = mediaProjection
            mediaProjection.registerCallback(projectionCallback, Handler(mainLooper))
            try {
                textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.ocr_init", error)
            }

            startFrameReader()
            ScreenFrameStore.setCapturing(true)
            IdraakDiagnostics.recordEvent(applicationContext, "screen_capture_started_by_user")
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.start", error)
            stopCapture()
            stopSelf()
        }
    }

    @Suppress("DEPRECATION")
    private fun startFrameReader() {
        val metrics = DisplayMetrics()
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi.coerceAtLeast(1)

        captureThread = HandlerThread("IdraakScreenCapture").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).also { reader ->
            reader.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: Exception) { null }
                    ?: return@setOnImageAvailableListener
                image.use { captured -> publishFrame(captured) }
            }, captureHandler)
        }

        virtualDisplay = projection?.createVirtualDisplay(
            "IdraakScreenUnderstanding",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        ) ?: throw IllegalStateException("Could not create the screen virtual display.")
    }

    private fun publishFrame(image: Image) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastFrameAt < MIN_FRAME_INTERVAL_MS) return
        lastFrameAt = now
        try {
            val plane = image.planes.firstOrNull() ?: return
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride < 4 || rowStride <= 0) return
            val width = image.width
            val height = image.height
            val buffer = plane.buffer
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val rowOffset = y * rowStride
                for (x in 0 until width) {
                    val offset = rowOffset + x * pixelStride
                    val red = buffer.get(offset).toInt() and 0xff
                    val green = buffer.get(offset + 1).toInt() and 0xff
                    val blue = buffer.get(offset + 2).toInt() and 0xff
                    val alpha = buffer.get(offset + 3).toInt() and 0xff
                    pixels[y * width + x] = android.graphics.Color.argb(alpha, red, green, blue)
                }
            }
            val cropped = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            val largest = maxOf(cropped.width, cropped.height)
            val finalFrame = if (largest > MAX_FRAME_DIMENSION) {
                val scale = MAX_FRAME_DIMENSION.toFloat() / largest.toFloat()
                Bitmap.createScaledBitmap(
                    cropped,
                    (cropped.width * scale).coerceAtLeast(1f).toInt(),
                    (cropped.height * scale).coerceAtLeast(1f).toInt(),
                    true
                ).also { if (it !== cropped) cropped.recycle() }
            } else cropped
            ScreenFrameStore.publish(finalFrame)
            runLocalOcr(finalFrame)
            runUrduArabicOcr(finalFrame)
            runIconUnderstanding(finalFrame)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.frame", error)
        }
    }

    /**
     * Runs bundled, on-device Latin-script OCR on a private bitmap copy.
     * Only one recognition task is allowed at a time to bound CPU and memory use.
     */
    private fun runLocalOcr(frame: Bitmap) {
        val recognizer = textRecognizer ?: return
        if (stopping.get() || !ocrInFlight.compareAndSet(false, true)) return

        val ocrBitmap = try {
            frame.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Could not copy screen frame for OCR.")
        } catch (error: Exception) {
            ocrInFlight.set(false)
            IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.ocr_copy", error)
            return
        }

        try {
            recognizer.process(InputImage.fromBitmap(ocrBitmap, 0))
                .addOnSuccessListener { result ->
                    if (!stopping.get()) ScreenTextStore.publish(result.text)
                }
                .addOnFailureListener { error ->
                    if (!stopping.get()) {
                        IdraakDiagnostics.recordNonFatal(
                            applicationContext,
                            "screen_capture.ocr_process",
                            error
                        )
                    }
                }
                .addOnCompleteListener {
                    if (!ocrBitmap.isRecycled) ocrBitmap.recycle()
                    ocrInFlight.set(false)
                    if (stopping.get()) closeTextRecognizer()
                }
        } catch (error: Exception) {
            if (!ocrBitmap.isRecycled) ocrBitmap.recycle()
            ocrInFlight.set(false)
            IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.ocr_submit", error)
        }
    }

    /** Runs lower-frequency Urdu/Arabic OCR on-device to limit CPU and memory pressure. */
    private fun runUrduArabicOcr(frame: Bitmap) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (stopping.get() || now - lastRtlOcrAt < MIN_RTL_OCR_INTERVAL_MS ||
            !rtlOcrInFlight.compareAndSet(false, true)
        ) return
        lastRtlOcrAt = now

        UrduArabicOcr.recognize(
            applicationContext,
            frame,
            onText = { text ->
                if (!stopping.get() && text.isNotBlank()) ScreenTextStore.publishRtl(text)
                rtlOcrInFlight.set(false)
            },
            onFailure = { error ->
                rtlOcrInFlight.set(false)
                if (!stopping.get() &&
                    error.message != "Urdu/Arabic OCR retry is temporarily delayed."
                ) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "screen_capture.urdu_arabic_ocr",
                        error
                    )
                }
            }
        )
    }

    /** Uses Accessibility bounds to crop only visible, unlabeled image controls. */
    private fun runIconUnderstanding(frame: Bitmap) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (stopping.get() || now - lastIconAnalysisAt < MIN_ICON_ANALYSIS_INTERVAL_MS ||
            !iconAnalysisInFlight.compareAndSet(false, true)
        ) return
        lastIconAnalysisAt = now

        val bounds = IdraakAccessibilityService.readUnlabeledIconBounds()
        if (bounds.isEmpty()) {
            ScreenTextStore.publishIconSummary("")
            iconAnalysisInFlight.set(false)
            return
        }

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

        ScreenTextStore.publishIconSummary("")
        MobileClipIconUnderstanding.analyze(
            applicationContext,
            frame,
            bounds,
            metrics.widthPixels.coerceAtLeast(1),
            metrics.heightPixels.coerceAtLeast(1),
            onResult = { summary ->
                if (!stopping.get()) ScreenTextStore.publishIconSummary(summary)
                iconAnalysisInFlight.set(false)
            },
            onFailure = { error ->
                iconAnalysisInFlight.set(false)
                if (!stopping.get() &&
                    error.message != "MobileCLIP model retry is temporarily delayed."
                ) {
                    IdraakDiagnostics.recordNonFatal(
                        applicationContext,
                        "screen_capture.mobileclip_icon_understanding",
                        error
                    )
                }
            }
        )
    }

    private fun closeTextRecognizer() {
        if (ocrInFlight.get()) return
        val recognizer = textRecognizer
        textRecognizer = null
        runCatching { recognizer?.close() }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this, 7312, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Idraak screen understanding is active")
            .setContentText("Screen frames stay on this device in memory only.")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(android.R.drawable.ic_media_pause, "STOP SCREEN CAPTURE", stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Screen understanding", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Visible notification while Idraak screen capture is active."
                    setShowBadge(false)
                }
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun stopCapture(stopProjection: Boolean = true) {
        if (!stopping.compareAndSet(false, true)) return
        try {
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { imageReader?.close() }
            imageReader = null
            val activeProjection = projection
            projection = null
            if (stopProjection && activeProjection != null) {
                runCatching { activeProjection.unregisterCallback(projectionCallback) }
                runCatching { activeProjection.stop() }
            }
        } finally {
            runCatching { captureHandler?.removeCallbacksAndMessages(null) }
            runCatching { captureThread?.quitSafely() }
            captureThread = null
            captureHandler = null
            ScreenFrameStore.setCapturing(false)
            ScreenTextStore.clear()
            closeTextRecognizer()
            UrduArabicOcr.release()
            MobileClipIconUnderstanding.release()
            runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
            if (Build.VERSION.SDK_INT >= 24) {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            } else {
                runCatching { stopForeground(true) }
            }
            IdraakDiagnostics.recordEvent(applicationContext, "screen_capture_stopped")
        }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.idraak.quantum.action.START_SCREEN_CAPTURE"
        const val ACTION_STOP = "com.idraak.quantum.action.STOP_SCREEN_CAPTURE"
        const val EXTRA_RESULT_CODE = "screen_capture_result_code"
        const val EXTRA_RESULT_DATA = "screen_capture_result_data"
        private const val CHANNEL_ID = "idraak_screen_capture"
        private const val NOTIFICATION_ID = 7311
        private const val MIN_FRAME_INTERVAL_MS = 900L
        private const val MIN_RTL_OCR_INTERVAL_MS = 2_700L
        private const val MIN_ICON_ANALYSIS_INTERVAL_MS = 12_000L
        private const val MAX_FRAME_DIMENSION = 1280

        @JvmStatic
        fun canShowForegroundNotification(context: Context): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT < 26) return true
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }
}
