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
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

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
    private val cancelRequested = AtomicBoolean(false)

    @Volatile private var activeConnection: HttpURLConnection? = null
    @Volatile private var engine: OfflineTts? = null

    /** Cancels a pending model download/extraction without waiting for prepare()'s monitor. */
    fun cancelPreparation() {
        cancelRequested.set(true)
        try { activeConnection?.disconnect() } catch (_: Exception) { }
    }

    private fun checkNotCancelled() {
        if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Offline Urdu voice preparation was cancelled.")
        }
    }

    @Synchronized
    fun prepare(onProgress: (Int) -> Unit = {}) {
        try {
            checkNotCancelled()
            check(downloadRoot.mkdirs() || downloadRoot.isDirectory) {
                "اردو وائس ماڈل کی ڈائریکٹری نہیں بن سکی۔"
            }
            recoverPreviousModel()
            if (isModelReady()) return
            downloadModel(onProgress)
            checkNotCancelled()
            extractModel()
            checkNotCancelled()
            check(isModelReady()) { "اردو نیورل وائس ماڈل مکمل طور پر انسٹال نہیں ہو سکا۔" }
        } catch (error: Exception) {
            if (error !is CancellationException) {
                IdraakDiagnostics.recordNonFatal(appContext, "voice.urdu_tts_model_prepare", error)
            }
            throw error
        }
    }

    @Synchronized
    fun generate(text: String, speed: Float = 1.0f): FloatAudio {
        checkNotCancelled()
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

    /**
     * Recover the last known-good model if Android stopped the process during
     * the staged-directory swap. A process can die after modelRoot is renamed
     * to the backup but before the staged model is installed.
     */
    private fun recoverPreviousModel() {
        val backup = File(downloadRoot, "urdu-fasih-int8.backup")
        if (!backup.exists()) return

        fun isValidModel(directory: File): Boolean {
            val model = File(directory, MODEL_FILE)
            val tokens = File(directory, TOKENS_FILE)
            return directory.isDirectory &&
                model.isFile && model.length() > MIN_MODEL_BYTES &&
                tokens.isFile && tokens.length() > MIN_TOKENS_BYTES
        }

        when {
            isValidModel(modelRoot) -> {
                // The new model was installed successfully; only backup cleanup was interrupted.
                backup.deleteRecursively()
            }
            isValidModel(backup) -> {
                // The swap was interrupted before a valid replacement became active.
                modelRoot.deleteRecursively()
                if (!backup.renameTo(modelRoot)) {
                    throw IllegalStateException(
                        "پرانا درست اردو وائس ماڈل بحال نہیں ہو سکا۔"
                    )
                }
            }
            else -> {
                // Neither directory contains a complete model; allow a clean download.
                modelRoot.deleteRecursively()
                backup.deleteRecursively()
            }
        }
    }

    private fun downloadModel(onProgress: (Int) -> Unit) {
        if (archive.isFile &&
            archive.length() == EXPECTED_ARCHIVE_BYTES &&
            sha256(archive) == EXPECTED_ARCHIVE_SHA256
        ) return
        // Remove an invalid or truncated previous archive before downloading a replacement.
        // File.renameTo() is not guaranteed to overwrite an existing destination on Android.
        if (archive.exists()) {
            check(archive.delete()) { "پرانا نامکمل وائس ماڈل آرکائیو حذف نہیں ہو سکا۔" }
        }
        if (partialArchive.exists()) {
            check(partialArchive.delete()) { "پچھلی نامکمل ڈاؤن لوڈ فائل حذف نہیں ہو سکی۔" }
        }
        checkNotCancelled()
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 90_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Idraak-Quantum-Offline-Voice")
        }
        activeConnection = connection
        try {
            checkNotCancelled()
            connection.connect()
            checkNotCancelled()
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
                        checkNotCancelled()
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
            check(received == EXPECTED_ARCHIVE_BYTES &&
                sha256(partialArchive) == EXPECTED_ARCHIVE_SHA256
            ) {
                "اردو وائس ماڈل کے سائز یا SHA-256 کی تصدیق ناکام ہوئی۔"
            }
            check(partialArchive.renameTo(archive)) { "وائس ماڈل محفوظ نہیں ہو سکا۔" }
        } catch (error: Exception) {
            if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
                throw CancellationException("Offline Urdu voice download was cancelled.").also {
                    it.initCause(error)
                }
            }
            throw error
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
            partialArchive.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractModel() {
        checkNotCancelled()
        check(!extractRoot.exists() || extractRoot.deleteRecursively()) {
            "پچھلی اردو وائس extraction directory صاف نہیں ہو سکی۔"
        }
        check(extractRoot.mkdirs() || extractRoot.isDirectory) {
            "اردو وائس extraction directory نہیں بن سکی۔"
        }
        var expanded = 0L
        try {
            BufferedInputStream(archive.inputStream()).use { buffered ->
                BZip2CompressorInputStream(buffered, true).use { bz2 ->
                    TarArchiveInputStream(bz2).use { tar ->
                        while (true) {
                            checkNotCancelled()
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
                                    checkNotCancelled()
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
            checkNotCancelled()
            // Install by renaming the complete staged directory on the same
            // filesystem. Keep the previous valid model until the new pair has
            // been verified, so an interrupted copy cannot destroy a working voice.
            val backup = File(downloadRoot, "urdu-fasih-int8.backup")
            backup.deleteRecursively()
            val hadPreviousModel = modelRoot.exists()
            if (hadPreviousModel && !modelRoot.renameTo(backup)) {
                throw IllegalStateException("پرانا اردو ماڈل محفوظ نہیں ہو سکا۔")
            }
            try {
                checkNotCancelled()
                if (!extractRoot.renameTo(modelRoot)) {
                    throw IllegalStateException("نیا اردو ماڈل انسٹال نہیں ہو سکا۔")
                }
                check(isModelReady()) { "نیا اردو ماڈل انسٹالیشن کے بعد درست نہیں ملا۔" }
                checkNotCancelled()
                backup.deleteRecursively()
                archive.delete()
            } catch (installError: Exception) {
                modelRoot.deleteRecursively()
                if (hadPreviousModel && backup.exists() && !backup.renameTo(modelRoot)) {
                    throw IllegalStateException(
                        "اردو ماڈل انسٹالیشن ناکام ہوئی اور پچھلا ماڈل بحال نہیں ہو سکا۔",
                        installError
                    )
                }
                throw installError
            }
        } catch (error: Exception) {
            extractRoot.deleteRecursively()
            if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
                // Keep a fully downloaded archive so a later user-triggered attempt
                // can retry extraction without downloading the model again.
                throw CancellationException("Offline Urdu voice extraction was cancelled.").also {
                    it.initCause(error)
                }
            }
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
        private const val EXPECTED_ARCHIVE_BYTES = 21_167_855L
        private const val EXPECTED_ARCHIVE_SHA256 =
            "5b4481d8fd03b849f9c9b7b484a51b34014ca7308c2aabd7f0f2688ed8721234"
        private const val MAX_MODEL_BYTES = 180L * 1024L * 1024L
        private const val MIN_MODEL_BYTES = 1_000_000L
        private const val MIN_TOKENS_BYTES = 100L
    }
}
