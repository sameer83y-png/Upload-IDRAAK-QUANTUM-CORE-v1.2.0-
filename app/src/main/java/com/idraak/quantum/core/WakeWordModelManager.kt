package com.idraak.quantum.core

import android.content.Context
import com.idraak.quantum.IdraakDiagnostics
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Downloads and safely extracts the official sherpa-onnx English KWS model once. */
class WakeWordModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "wake-word")
    private val modelDir = File(root, MODEL_DIR)
    private val archive = File(root, "kws-model.tar.bz2")
    private val partial = File(root, "kws-model.tar.bz2.part")
    private val cancelRequested = AtomicBoolean(false)
    @Volatile private var activeConnection: HttpURLConnection? = null

    data class ModelFiles(
        val encoder: File, val decoder: File, val joiner: File,
        val tokens: File, val keywords: File
    )

    @Synchronized
    fun prepare(): ModelFiles {
        return try {
            checkNotCancelled()
            check(root.mkdirs() || root.isDirectory) { "Could not create the wake-word model directory." }
            recoverPreviousModel()

            // Reuse a cached model only when all required model files are present.
            // Previously, any existing directory triggered custom-keyword installation
            // before checking for tokens.txt. A partial/corrupt cache without that file
            // threw immediately and permanently blocked the normal redownload recovery.
            if (findFiles() != null) {
                installIdraakWakePhrase()
                return findFiles()
                    ?: throw IllegalStateException("Wake-word model files became incomplete.")
            }

            // A partial cache is recoverable: download and atomically replace it rather
            // than trying to configure a wake phrase against a missing vocabulary.
            download()
            extract()
            installIdraakWakePhrase()
            findFiles() ?: throw IllegalStateException("Wake-word model files are incomplete.")
        } catch (error: Exception) {
            if (error !is CancellationException) {
                IdraakDiagnostics.recordNonFatal(appContext, "voice.wake_word_model_prepare", error)
            }
            throw error
        }
    }

    /** Cancels a pending download/extraction without waiting for prepare() monitor. */
    fun cancel() {
        cancelRequested.set(true)
        try { activeConnection?.disconnect() } catch (_: Exception) { }
    }

    private fun checkNotCancelled() {
        if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Wake-word model preparation was cancelled.")
        }
    }

    /** Restore the last valid model if the process stopped during a directory swap. */
    private fun recoverPreviousModel() {
        val backup = File(root, "wake-word-model.backup")
        if (!backup.exists()) return

        // A process can stop after the staged directory is renamed but before
        // its model files are validated. Preserve the last known-good backup
        // unless the current model is independently verified as complete.
        val currentModelValid = findFiles(modelDir) != null
        val backupModelValid = findFiles(backup) != null
        when {
            currentModelValid -> backup.deleteRecursively()
            backupModelValid -> {
                modelDir.deleteRecursively()
                if (!backup.renameTo(modelDir)) {
                    throw IllegalStateException("Could not restore the previous wake-word model.")
                }
            }
            else -> {
                modelDir.deleteRecursively()
                backup.deleteRecursively()
            }
        }
    }

    private fun download() {
        checkNotCancelled()
        // A cancelled extraction deliberately keeps the complete archive. Reuse it
        // on the next attempt instead of downloading again or trying to rename over it.
        if (archive.isFile &&
            archive.length() == EXPECTED_ARCHIVE_BYTES &&
            sha256(archive) == EXPECTED_ARCHIVE_SHA256
        ) return
        if (archive.exists() && !archive.delete()) {
            throw IllegalStateException("Could not remove an invalid cached wake-word archive.")
        }
        if (partial.exists() && !partial.delete()) {
            throw IllegalStateException("Could not remove an incomplete wake-word download.")
        }
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 90000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Idraak-Quantum")
        }
        activeConnection = connection
        try {
            checkNotCancelled()
            connection.connect()
            checkNotCancelled()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Wake-word model download failed. Check internet.")
            }
            val expected = connection.contentLengthLong
            if (expected > MAX_ARCHIVE || expected in 1 until MIN_ARCHIVE) {
                throw IllegalStateException("Unexpected wake-word model size.")
            }
            var received = 0L
            connection.inputStream.use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        checkNotCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        if (received > MAX_ARCHIVE) throw IllegalStateException("Wake-word model is too large.")
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (received != EXPECTED_ARCHIVE_BYTES ||
                sha256(partial) != EXPECTED_ARCHIVE_SHA256
            ) {
                throw IllegalStateException("Wake-word archive size or SHA-256 verification failed.")
            }
            checkNotCancelled()
            if (!partial.renameTo(archive)) throw IllegalStateException("Could not save wake-word model.")
        } catch (error: Exception) {
            if (cancelRequested.get()) {
                throw CancellationException("Wake-word model download was cancelled.").also { it.initCause(error) }
            }
            throw error
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
            partial.delete()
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

    private fun extract() {
        val staging = File(root, "extracting")
        check(!staging.exists() || staging.deleteRecursively()) {
            "Could not clear the previous wake-word extraction directory."
        }
        check(staging.mkdirs() || staging.isDirectory) {
            "Could not create the wake-word extraction directory."
        }
        var total = 0L
        try {
            BufferedInputStream(archive.inputStream()).use { input ->
                BZip2CompressorInputStream(input, true).use { bz2 ->
                    TarArchiveInputStream(bz2).use { tar ->
                        while (true) {
                            checkNotCancelled()
                            val entry = tar.nextTarEntry ?: break
                            if (!entry.isFile) continue
                            val relative = entry.name
                            if (relative.startsWith("/") || relative.split('/').any { it == ".." }) {
                                throw IllegalStateException("Unsafe path in wake-word archive.")
                            }
                            val destination = File(staging, relative)
                            if (!destination.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                                throw IllegalStateException("Unsafe wake-word archive path.")
                            }
                            if (entry.size < 0 || entry.size > MAX_FILE) throw IllegalStateException("Wake-word file too large.")
                            total += entry.size
                            if (total > MAX_EXPANDED) throw IllegalStateException("Wake-word archive expanded beyond limit.")
                            destination.parentFile?.mkdirs()
                            FileOutputStream(destination).use { output ->
                                val buffer = ByteArray(65536)
                                var remaining = entry.size
                                while (remaining > 0) {
                                    checkNotCancelled()
                                    val count = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    if (count < 0) throw IllegalStateException("Truncated wake-word archive.")
                                    output.write(buffer, 0, count)
                                    remaining -= count
                                }
                            }
                        }
                    }
                }
            }
            checkNotCancelled()
            val stagedModel = File(staging, MODEL_DIR)
            if (findFiles(stagedModel) == null) throw IllegalStateException("Required wake-word model files are missing.")
            // Keep the previous valid model recoverable until the staged model is installed.
            val backup = File(root, "wake-word-model.backup")
            backup.deleteRecursively()
            val hadPreviousModel = modelDir.exists()
            if (hadPreviousModel && !modelDir.renameTo(backup)) {
                throw IllegalStateException("Could not preserve the previous wake-word model.")
            }
            try {
                checkNotCancelled()
                if (!stagedModel.renameTo(modelDir)) {
                    throw IllegalStateException("Could not install wake-word model.")
                }
                checkNotCancelled()
                backup.deleteRecursively()
                archive.delete()
            } catch (installError: Exception) {
                modelDir.deleteRecursively()
                if (hadPreviousModel && backup.exists() && !backup.renameTo(modelDir)) {
                    throw IllegalStateException(
                        "Wake-word model installation failed and the previous model could not be restored.",
                        installError
                    )
                }
                throw installError
            }
        } catch (error: Exception) {
            staging.deleteRecursively()
            partial.delete()
            if (cancelRequested.get() || Thread.currentThread().isInterrupted) {
                // The archive is already fully downloaded. Keep it so the next
                // user-enabled attempt can resume at extraction instead of
                // downloading the wake model again.
                throw CancellationException("Wake-word model extraction was cancelled.").also { it.initCause(error) }
            }
            archive.delete()
            throw error
        }
    }

    /**
     * Install the generated IDRAAK BPE sequence only after checking every token
     * against the exact vocabulary shipped with this KWS model. This prevents
     * sherpa-onnx from returning a null native stream for an unknown token.
     */
    private fun installIdraakWakePhrase() {
        val generatedAsset = appContext.assets.open(WAKE_KEYWORDS_ASSET)
            .bufferedReader()
            .use { it.readText() }
        val generated = WakePhraseTokenPolicy.normalizeKeywordLine(generatedAsset)
            ?: throw IllegalStateException(
                "Idraak wake phrase list must contain at least one valid BPE keyword line."
            )

        val tokensFile = File(modelDir, "tokens.txt")
        require(tokensFile.isFile) { "Wake-word model vocabulary is missing." }
        val vocabulary = tokensFile.readLines()
            .mapNotNull { line -> line.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotBlank() } }
            .toSet()
        val missing = WakePhraseTokenPolicy.missingTokens(generated, vocabulary)
        require(missing.isEmpty()) {
            "Idraak wake phrase contains tokens not present in this model: ${missing.joinToString(", ")}"
        }

        val destination = File(modelDir, "keywords.txt")
        if (destination.isFile && destination.readText() == "$generated\n") return
        val temporary = File(modelDir, "keywords.txt.part")
        temporary.writeText("$generated\n")
        if (destination.exists() && !destination.delete()) {
            temporary.delete()
            throw IllegalStateException("Could not replace the default wake phrase list.")
        }
        if (!temporary.renameTo(destination)) {
            temporary.delete()
            throw IllegalStateException("Could not install the Idraak wake phrase list.")
        }
    }

    private fun findFiles(base: File = modelDir): ModelFiles? {
        if (!base.isDirectory) return null
        // Generated wake keywords may be only a few dozen bytes; do not apply the model-file threshold.
        fun file(name: String, minimumBytes: Long = MIN_MODEL_FILE_BYTES) =
            File(base, name).takeIf { it.isFile && it.length() >= minimumBytes }
        val encoder = file("encoder-epoch-12-avg-2-chunk-16-left-64.onnx") ?: return null
        val decoder = file("decoder-epoch-12-avg-2-chunk-16-left-64.onnx") ?: return null
        val joiner = file("joiner-epoch-12-avg-2-chunk-16-left-64.onnx") ?: return null
        val tokens = file("tokens.txt", minimumBytes = MIN_TOKENS_BYTES) ?: return null
        val keywords = file("keywords.txt", minimumBytes = 1L) ?: return null
        return ModelFiles(encoder, decoder, joiner, tokens, keywords)
    }

    companion object {
        private const val MODEL_DIR = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
        private const val WAKE_KEYWORDS_ASSET = "idraak_wake_keywords.txt"
        private const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2"
        private const val MIN_ARCHIVE = 5L * 1024L * 1024L
        private const val MAX_ARCHIVE = 40L * 1024L * 1024L
        private const val MAX_FILE = 30L * 1024L * 1024L
        private const val MAX_EXPANDED = 60L * 1024L * 1024L
        private const val MIN_MODEL_FILE_BYTES = 100_000L
        private const val MIN_TOKENS_BYTES = 10_000L
    }
}

internal object WakePhraseTokenPolicy {
    /**
     * Sherpa accepts one BPE keyword per line. Normalize all non-empty lines
     * while rejecting malformed tokens before native stream creation.
     */
    fun normalizeKeywordLine(content: String): String? {
        val lines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty()) return null
        val normalized = lines.map { line ->
            val tokens = line.split(Regex("\\s+"))
            if (tokens.isEmpty() || tokens.any { it.isBlank() || it.contains('/') }) return null
            tokens.joinToString(" ")
        }.distinct()
        return normalized.joinToString("\n")
    }

    fun missingTokens(keywordLine: String, vocabulary: Set<String>): List<String> =
        keywordLine.lineSequence()
            .flatMap { it.trim().split(Regex("\\s+")).asSequence() }
            .filter { it.isNotBlank() && it !in vocabulary }
            .distinct()
            .toList()
}

/** Native Sherpa handles must be non-zero before their Kotlin wrappers are used. */
internal object WakeWordNativeHandlePolicy {
    fun isUsable(nativePointer: Long): Boolean = nativePointer != 0L
}
