package com.idraak.quantum.core

import android.content.Context
import com.idraak.quantum.IdraakDiagnostics
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Offline Urdu neural TTS foundation.
 * Call prepare() and generate() from a worker thread.
 */
class OfflineUrduNeuralTts(context: Context) {
    private val appContext = context.applicationContext
    private val modelRoot = File(appContext.filesDir, "offline-speech/urdu-fasih-int8")
    private val downloadRoot = File(appContext.filesDir, "offline-speech")
    private val archive = File(downloadRoot, "urdu-fasih-int8.tar.bz2")
    private val partialArchive = File(downloadRoot, "urdu-fasih-int8.tar.bz2.part")
    private val extractRoot = File(downloadRoot, "urdu-fasih-int8.extracting")

    @Volatile
    private var engine: OfflineTts? = null

    @Synchronized
    fun prepare(onProgress: (Int) -> Unit = {}) {
        try {
            if (isModelReady()) return
            downloadRoot.mkdirs()
            downloadModel(onProgress)
            extractModel()
            check(isModelReady()) { "اردو نیورل وائس ماڈل مکمل طور پر انسٹال نہیں ہو سکا۔" }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(appContext, "voice.urdu_tts_model_prepare", error)
            throw error
        }
    }

    @Synchronized
    fun generate(text: String, speed: Float = 1.0f): FloatAudio {
        require(text.isNotBlank()) { "بولنے کے لیے متن خالی ہے۔" }
        check(isModelReady()) { "اردو نیورل وائس ماڈل ابھی تیار نہیں۔" }

        val tts = engine ?: run {
            piperPhonemizeInitialize(appContext)
            val config = getOfflineTtsConfig(
                modelDir = modelRoot.absolutePath,
                modelName = MODEL_FILE,
                numThreads = 2
            )
            OfflineTts(config = config).also { engine = it }
        }

        val phonemes = piperPhonemizeText(text, PHONEMIZER_LANGUAGE)
            ?: throw IllegalStateException("اردو متن کی آواز میں تبدیلی ناکام ہوئی۔")
        val codepoints = try {
            Array(phonemes.numSentences) { index -> phonemes.getPhonemes(index) }
        } finally {
            phonemes.close()
        }
        check(codepoints.isNotEmpty() && codepoints.any { it.isNotEmpty() }) {
            "اردو متن سے صوتی حروف تیار نہیں ہو سکے۔"
        }

        val generated = tts.generateWithConfig(
            text = "",
            config = GenerationConfig(
                speed = speed.coerceIn(0.7f, 1.3f),
                phonemeCodepoints = codepoints
            )
        )
        check(generated.samples.isNotEmpty() && generated.sampleRate > 0) {
            "اردو آواز تیار نہیں ہو سکی۔"
        }
        return FloatAudio(generated.samples, generated.sampleRate)
    }

    @Synchronized
    fun release() {
        try {
            engine?.release()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(
                appContext,
                "voice.urdu_tts_engine_cleanup",
                error
            )
            // Native cleanup failure must not strand the voice screen or service.
        } finally {
            engine = null
        }
    }

    data class FloatAudio(val samples: FloatArray, val sampleRate: Int)

    /** True only when the user-triggered download has already installed both model files. */
    fun isModelReady(): Boolean {
        val model = File(modelRoot, MODEL_FILE)
        val tokens = File(modelRoot, TOKENS_FILE)
        return model.isFile && model.length() > MIN_MODEL_BYTES &&
            tokens.isFile && tokens.length() > MIN_TOKENS_BYTES
    }

    private fun downloadModel(onProgress: (Int) -> Unit) {
        if (archive.isFile && archive.length() in MIN_ARCHIVE_BYTES..MAX_ARCHIVE_BYTES) return
        // Remove an invalid or truncated previous archive before downloading a replacement.
        // File.renameTo() is not guaranteed to overwrite an existing destination on Android.
        if (archive.exists()) {
            check(archive.delete()) { "پرانا نامکمل وائس ماڈل آرکائیو حذف نہیں ہو سکا۔" }
        }
        if (partialArchive.exists()) {
            check(partialArchive.delete()) { "پچھلی نامکمل ڈاؤن لوڈ فائل حذف نہیں ہو سکی۔" }
        }
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 90_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Idraak-Quantum-Offline-Voice")
        }
        try {
            connection.connect()
            check(connection.responseCode in 200..299) {
                "اردو وائس ماڈل ڈاؤن لوڈ نہیں ہو سکا۔ انٹرنیٹ چیک کریں۔"
            }
            val expected = connection.contentLengthLong
            check(expected <= MAX_ARCHIVE_BYTES) { "وائس ماڈل کا سائز محفوظ حد سے زیادہ ہے۔" }
            var received = 0L
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(partialArchive)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        check(received <= MAX_ARCHIVE_BYTES) { "وائس ماڈل ڈاؤن لوڈ حد سے بڑا ہے۔" }
                        output.write(buffer, 0, count)
                        if (expected > 0L) {
                            onProgress((received * 100L / expected).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            check(received in MIN_ARCHIVE_BYTES..MAX_ARCHIVE_BYTES) {
                "وائس ماڈل کی فائل نامکمل ہے۔"
            }
            check(partialArchive.renameTo(archive)) { "وائس ماڈل محفوظ نہیں ہو سکا۔" }
        } finally {
            connection.disconnect()
            partialArchive.delete()
        }
    }

    private fun extractModel() {
        extractRoot.deleteRecursively()
        extractRoot.mkdirs()
        var expanded = 0L
        try {
            BufferedInputStream(archive.inputStream()).use { buffered ->
                BZip2CompressorInputStream(buffered, true).use { bz2 ->
                    TarArchiveInputStream(bz2).use { tar ->
                        while (true) {
                            val entry = tar.nextTarEntry ?: break
                            if (!entry.isFile) continue
                            val baseName = entry.name.replace('\\', '/').substringAfterLast('/')
                            if (baseName != MODEL_FILE && baseName != TOKENS_FILE) continue
                            check(entry.size in 1..MAX_MODEL_BYTES) {
                                "وائس ماڈل آرکائیو میں غیر محفوظ فائل سائز ملا۔"
                            }
                            expanded += entry.size
                            check(expanded <= MAX_MODEL_BYTES) {
                                "وائس ماڈل کا مجموعی سائز حد سے زیادہ ہے۔"
                            }
                            FileOutputStream(File(extractRoot, baseName)).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var remaining = entry.size
                                while (remaining > 0) {
                                    val count = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    check(count > 0) { "وائس ماڈل آرکائیو نامکمل ہے۔" }
                                    output.write(buffer, 0, count)
                                    remaining -= count
                                }
                            }
                        }
                    }
                }
            }

            val model = File(extractRoot, MODEL_FILE)
            val tokens = File(extractRoot, TOKENS_FILE)
            check(model.isFile && model.length() > MIN_MODEL_BYTES &&
                tokens.isFile && tokens.length() > MIN_TOKENS_BYTES) {
                "ڈاؤن لوڈ شدہ اردو ماڈل میں ضروری فائلیں نہیں ملیں۔"
            }
            modelRoot.deleteRecursively()
            check(modelRoot.mkdirs() || modelRoot.isDirectory) { "اردو ماڈل فولڈر نہیں بن سکا۔" }
            model.copyTo(File(modelRoot, MODEL_FILE), overwrite = true)
            tokens.copyTo(File(modelRoot, TOKENS_FILE), overwrite = true)
            archive.delete()
        } catch (error: Exception) {
            extractRoot.deleteRecursively()
            archive.delete()
            throw error
        }
    }

    companion object {
        private const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-ur_PK-fasih-medium-int8.tar.bz2"
        private const val MODEL_FILE = "ur_PK-fasih-medium.onnx"
        private const val TOKENS_FILE = "tokens.txt"
        private const val PHONEMIZER_LANGUAGE = "ur"
        private const val MIN_ARCHIVE_BYTES = 10_000_000L
        private const val MAX_ARCHIVE_BYTES = 40L * 1024L * 1024L
        private const val MAX_MODEL_BYTES = 180L * 1024L * 1024L
        private const val MIN_MODEL_BYTES = 1_000_000L
        private const val MIN_TOKENS_BYTES = 100L
    }
}
