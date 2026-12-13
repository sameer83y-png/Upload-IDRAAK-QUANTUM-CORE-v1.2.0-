package com.idraak.quantum.core

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Optional on-device Urdu/Arabic OCR.
 *
 * The two official tessdata_fast models are downloaded only after the user starts
 * a screen-capture session. Images are never sent to the model host; only model
 * files are downloaded. Once installed, recognition works without a network.
 */
object UrduArabicOcr {
    private const val MODEL_BASE_URL =
        "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/"
    private const val MAX_MODEL_BYTES = 12L * 1024L * 1024L
    private const val MIN_MODEL_BYTES = 250L * 1024L
    private const val MIN_RETRY_INTERVAL_MS = 60_000L

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "IdraakUrduArabicOcr").apply { isDaemon = true }
    }

    @Volatile
    private var engine: TessBaseAPI? = null

    @Volatile
    private var lastInitAttemptAt = 0L

    fun recognize(
        context: Context,
        frame: Bitmap,
        onText: (String) -> Unit,
        onFailure: (Throwable) -> Unit
    ) {
        val bitmapCopy = try {
            frame.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Could not copy the screen frame for Urdu/Arabic OCR.")
        } catch (error: Exception) {
            onFailure(error)
            return
        }

        worker.execute {
            try {
                val tess = getOrCreateEngine(context.applicationContext)
                tess.setImage(bitmapCopy)
                val recognized = tess.getUTF8Text().orEmpty().trim()
                val confidence = tess.meanConfidence()
                tess.clear()

                // Avoid publishing Latin-only noise from an RTL model.
                val hasArabicScript = recognized.any { character ->
                    val code = character.code
                    code in 0x0600..0x06FF ||
                        code in 0x0750..0x077F ||
                        code in 0x08A0..0x08FF ||
                        code in 0xFB50..0xFDFF ||
                        code in 0xFE70..0xFEFF
                }
                if (hasArabicScript && recognized.length >= 2 && confidence >= 25) {
                    onText(recognized.take(6_000))
                } else {
                    onText("")
                }
            } catch (error: Exception) {
                onFailure(error)
            } finally {
                if (!bitmapCopy.isRecycled) bitmapCopy.recycle()
            }
        }
    }

    /** Releases native memory after the user ends the screen-capture session. */
    fun release() {
        worker.execute {
            runCatching { engine?.recycle() }
            engine = null
            lastInitAttemptAt = 0L
        }
    }

    private fun getOrCreateEngine(context: Context): TessBaseAPI {
        engine?.let { return it }
        val now = System.currentTimeMillis()
        if (now - lastInitAttemptAt < MIN_RETRY_INTERVAL_MS) {
            throw IllegalStateException("Urdu/Arabic OCR retry is temporarily delayed.")
        }
        lastInitAttemptAt = now

        val root = File(context.filesDir, "idraak_ocr")
        val tessData = File(root, "tessdata")
        if (!tessData.exists() && !tessData.mkdirs()) {
            throw IllegalStateException("Could not create private OCR model directory.")
        }

        ensureModel(tessData, "urd")
        ensureModel(tessData, "ara")

        val candidate = TessBaseAPI()
        if (!candidate.init(root.absolutePath, "urd+ara", TessBaseAPI.OEM_LSTM_ONLY)) {
            candidate.recycle()
            throw IllegalStateException("Tesseract could not initialize the Urdu/Arabic language models.")
        }
        engine = candidate
        return candidate
    }

    private fun ensureModel(directory: File, language: String) {
        val destination = File(directory, "$language.traineddata")
        if (destination.isFile &&
            destination.length() in MIN_MODEL_BYTES..MAX_MODEL_BYTES
        ) return

        destination.delete()
        val temporary = File(directory, "$language.traineddata.part")
        temporary.delete()

        val connection = (URL("$MODEL_BASE_URL$language.traineddata")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Idraak-Quantum-OCR")
        }

        try {
            connection.connect()
            if (connection.responseCode !in 200..299 ||
                connection.url.protocol != "https" ||
                connection.url.host != "raw.githubusercontent.com"
            ) {
                throw IllegalStateException("Official $language OCR model download was not available.")
            }

            val expectedLength = connection.contentLengthLong
            if (expectedLength >= 0L && expectedLength !in MIN_MODEL_BYTES..MAX_MODEL_BYTES) {
                throw IllegalStateException("The $language OCR model size was outside the accepted limit.")
            }

            var received = 0L
            connection.inputStream.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        if (received > MAX_MODEL_BYTES) {
                            throw IllegalStateException("The $language OCR model exceeded the size limit.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }

            if ((expectedLength >= 0L && received != expectedLength) || received < MIN_MODEL_BYTES) {
                throw IllegalStateException("The $language OCR model download was incomplete.")
            }
            if (!temporary.renameTo(destination)) {
                throw IllegalStateException("Could not install the $language OCR model.")
            }
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }
}
