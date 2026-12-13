package com.idraak.quantum.core

import android.content.Context
import com.idraak.quantum.IdraakDiagnostics
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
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
 * Downloads the multilingual Whisper tiny model once.
 * Recognition itself runs locally; the first model download needs internet.
 */
class OfflineWhisperModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "offline-speech")
    private val modelDir = File(root, "whisper-tiny")
    private val archiveFile = File(root, "whisper-tiny.tar.bz2")
    private val archiveTemp = File(root, "whisper-tiny.tar.bz2.part")
    private val extractTemp = File(root, "whisper-tiny.extracting")
    private val cancelRequested = AtomicBoolean(false)
    @Volatile private var activeConnection: HttpURLConnection? = null

    data class ModelFiles(val encoder: File, val decoder: File, val tokens: File)

    @Synchronized
    fun prepare(onProgress: (Int) -> Unit = {}): ModelFiles {
        return try {
            checkNotCancelled()
            check(root.mkdirs() || root.isDirectory) { "Could not create the offline voice model directory." }
            recoverPreviousModel()
            findModelFiles()?.let { return it }

            downloadModel(onProgress)
            extractModel()
            findModelFiles()
                ?: throw IllegalStateException("آف لائن وائس ماڈل مکمل نہیں ہوا۔ دوبارہ ڈاؤن لوڈ کریں۔")
        } catch (error: Exception) {
            if (error !is CancellationException) {
                IdraakDiagnostics.recordNonFatal(appContext, "voice.whisper_model_prepare", error)
            }
            throw error
        }
    }

    /** Interrupts a pending network read without waiting for the synchronized prepare() call. */
    fun cancel() {
        cancelRequested.set(true)
        try { activeConnection?.disconnect() } catch (_: Exception) { }
    }

    private fun checkNotCancelled() {
        if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Voice model preparation was cancelled.")
        }
    }

    /** Restore the last valid model if the process stopped during a directory swap. */
    private fun recoverPreviousModel() {
        val backup = File(root, "whisper-tiny.backup")
        if (!backup.exists()) return

        // A process can be killed after the staged directory is renamed into place
        // but before its files are validated. Do not delete the last known-good
        // backup merely because the new directory happens to exist.
        val currentModelValid = findModelFiles(modelDir) != null
        val backupModelValid = findModelFiles(backup) != null
        when {
            currentModelValid -> backup.deleteRecursively()
            backupModelValid -> {
                modelDir.deleteRecursively()
                if (!backup.renameTo(modelDir)) {
                    throw IllegalStateException("پرانا وائس ماڈل بحال نہیں ہو سکا۔")
                }
            }
            else -> {
                modelDir.deleteRecursively()
                backup.deleteRecursively()
            }
        }
    }

    private fun downloadModel(onProgress: (Int) -> Unit) {
        checkNotCancelled()
        if (archiveFile.isFile &&
            archiveFile.length() == EXPECTED_ARCHIVE_BYTES &&
            sha256(archiveFile) == EXPECTED_ARCHIVE_SHA256
        ) return
        if (archiveFile.exists() && !archiveFile.delete()) {
            throw IllegalStateException("Could not remove an invalid cached Whisper archive.")
        }
        archiveTemp.delete()

        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Idraak-Quantum-Offline-Voice")
        }

        activeConnection = connection
        try {
            checkNotCancelled()
            connection.connect()
            checkNotCancelled()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("وائس ماڈل ڈاؤن لوڈ نہیں ہو سکا۔ انٹرنیٹ چیک کریں۔")
            }
            val expected = connection.contentLengthLong
            if (expected > MAX_ARCHIVE_BYTES) {
                throw IllegalStateException("وائس ماڈل کا سائز محفوظ حد سے زیادہ ہے۔")
            }

            var received = 0L
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(archiveTemp)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkNotCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        if (received > MAX_ARCHIVE_BYTES) {
                            throw IllegalStateException("وائس ماڈل ڈاؤن لوڈ حد سے بڑا ہے۔")
                        }
                        output.write(buffer, 0, count)
                        if (expected > 0L) {
                            onProgress(((received * 100L) / expected).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (received != EXPECTED_ARCHIVE_BYTES ||
                sha256(archiveTemp) != EXPECTED_ARCHIVE_SHA256
            ) {
                throw IllegalStateException("Whisper archive size or SHA-256 verification failed.")
            }
            checkNotCancelled()
            if (!archiveTemp.renameTo(archiveFile)) {
                throw IllegalStateException("وائس ماڈل فائل محفوظ نہیں ہو سکی۔")
            }
        } catch (error: Exception) {
            if (cancelRequested.get()) {
                throw CancellationException("Voice model download was cancelled.").also { it.initCause(error) }
            }
            throw error
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
            archiveTemp.delete()
        }
    }

    private fun extractModel() {
        check(!extractTemp.exists() || extractTemp.deleteRecursively()) {
            "Could not clear the previous Whisper extraction directory."
        }
        check(extractTemp.mkdirs() || extractTemp.isDirectory) {
            "Could not create the Whisper extraction directory."
        }
        var expandedBytes = 0L

        try {
            BufferedInputStream(archiveFile.inputStream()).use { buffered ->
                BZip2CompressorInputStream(buffered, true).use { bz2 ->
                    TarArchiveInputStream(bz2).use { tar ->
                        while (true) {
                            checkNotCancelled()
                            val entry = tar.nextTarEntry ?: break
                            if (!entry.isFile) continue

                            val destination = File(extractTemp, entry.name)
                            val safeRoot = extractTemp.canonicalPath + File.separator
                            if (!destination.canonicalPath.startsWith(safeRoot)) {
                                throw IllegalStateException("وائس ماڈل آرکائیو میں غلط فائل راستہ ہے۔")
                            }
                            if (entry.size < 0L || entry.size > MAX_MODEL_BYTES) {
                                throw IllegalStateException("وائس ماڈل کی فائل حد سے بڑی ہے۔")
                            }
                            expandedBytes += entry.size
                            if (expandedBytes > MAX_MODEL_BYTES) {
                                throw IllegalStateException("وائس ماڈل کا مجموعی سائز حد سے زیادہ ہے۔")
                            }

                            destination.parentFile?.mkdirs()
                            FileOutputStream(destination).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var remaining = entry.size
                                while (remaining > 0L) {
                                    checkNotCancelled()
                                    val count = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    if (count < 0) throw IllegalStateException("وائس ماڈل آرکائیو نامکمل ہے۔")
                                    output.write(buffer, 0, count)
                                    remaining -= count
                                }
                            }
                        }
                    }
                }
            }

            checkNotCancelled()
            if (findModelFiles(extractTemp) == null) {
                throw IllegalStateException("ڈاؤن لوڈ شدہ وائس ماڈل میں ضروری فائلیں نہیں ملیں۔")
            }
            // Keep the previous valid model recoverable until the staged model is installed.
            val backup = File(root, "whisper-tiny.backup")
            backup.deleteRecursively()
            val hadPreviousModel = modelDir.exists()
            if (hadPreviousModel && !modelDir.renameTo(backup)) {
                throw IllegalStateException("پرانا وائس ماڈل محفوظ نہیں ہو سکا۔")
            }
            try {
                checkNotCancelled()
                if (!extractTemp.renameTo(modelDir)) {
                    throw IllegalStateException("وائس ماڈل انسٹال نہیں ہو سکا۔")
                }
                if (findModelFiles() == null) {
                    throw IllegalStateException("وائس ماڈل انسٹالیشن مکمل نہیں ہوئی۔")
                }
                checkNotCancelled()
                backup.deleteRecursively()
                archiveFile.delete()
            } catch (installError: Exception) {
                modelDir.deleteRecursively()
                if (hadPreviousModel && backup.exists() && !backup.renameTo(modelDir)) {
                    throw IllegalStateException(
                        "وائس ماڈل انسٹالیشن ناکام ہوئی اور پچھلا ماڈل بحال نہیں ہو سکا۔",
                        installError
                    )
                }
                throw installError
            }
        } catch (error: Exception) {
            extractTemp.deleteRecursively()
            if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
                // Keep the complete downloaded archive; a later user-enabled retry
                // can restart extraction without downloading the large model again.
                throw CancellationException("Voice model extraction was cancelled.").also { it.initCause(error) }
            }
            archiveFile.delete()
            throw error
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

    private fun findModelFiles(base: File = modelDir): ModelFiles? {
        if (!base.exists()) return null
        // Use a matching encoder/decoder pair: never combine quantized and full-precision files.
        val files = base.walkTopDown().filter { it.isFile }.toList()
        val selectedPair = WhisperModelSelectionPolicy.select(files.map { it.name }.toSet())
            ?: return null
        val encoder = files.firstOrNull { it.name == selectedPair.first }
        val decoder = files.firstOrNull { it.name == selectedPair.second }
        val tokens = files.firstOrNull { it.name == "tiny-tokens.txt" }
        if (encoder == null || decoder == null || tokens == null) return null
        if (encoder.length() < 1_000_000L || decoder.length() < 1_000_000L || tokens.length() < 10_000L) return null
        return ModelFiles(encoder, decoder, tokens)
    }

    companion object {
        private const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2"
        private const val MAX_ARCHIVE_BYTES = 150L * 1024L * 1024L
        private const val EXPECTED_ARCHIVE_BYTES = 116_204_861L
        private const val EXPECTED_ARCHIVE_SHA256 =
            "c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1"
        private const val MAX_MODEL_BYTES = 350L * 1024L * 1024L
    }
}


/** Selects a compatible Whisper encoder/decoder pair, preferring lower-memory INT8 models. */
internal object WhisperModelSelectionPolicy {
    fun select(availableNames: Set<String>): Pair<String, String>? {
        val int8Encoder = "tiny-encoder.int8.onnx"
        val int8Decoder = "tiny-decoder.int8.onnx"
        if (int8Encoder in availableNames && int8Decoder in availableNames) {
            return int8Encoder to int8Decoder
        }

        val encoder = "tiny-encoder.onnx"
        val decoder = "tiny-decoder.onnx"
        return if (encoder in availableNames && decoder in availableNames) {
            encoder to decoder
        } else {
            null
        }
    }
}
