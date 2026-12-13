package com.idraak.quantum.core

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal class OwnerVoiceModelManager(context: Context) {
    private val modelDirectory = File(context.applicationContext.filesDir, "owner_voice")
    private val modelFile = File(modelDirectory, MODEL_NAME)

    @Synchronized
    fun prepare(): File {
        check(modelDirectory.mkdirs() || modelDirectory.isDirectory) {
            "Could not create the owner voice model directory."
        }
        if (modelFile.isFile &&
            modelFile.length() == EXPECTED_SIZE &&
            sha256(modelFile) == EXPECTED_SHA256
        ) return modelFile

        if (modelFile.exists() && !modelFile.delete()) {
            throw IllegalStateException("Could not replace the invalid owner voice model.")
        }
        val partial = File(modelDirectory, "$MODEL_NAME.part")
        partial.delete()

        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Idraak-Quantum")
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Owner voice model download failed. Check internet.")
            }
            val received = connection.inputStream.use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > EXPECTED_SIZE) {
                            throw IllegalStateException("Owner voice model exceeded its expected size.")
                        }
                        output.write(buffer, 0, count)
                    }
                    total
                }
            }
            if (received != EXPECTED_SIZE || sha256(partial) != EXPECTED_SHA256) {
                throw IllegalStateException("Owner voice model integrity check failed.")
            }
            if (!partial.renameTo(modelFile)) {
                throw IllegalStateException("Could not save the verified owner voice model.")
            }
        } catch (error: Exception) {
            partial.delete()
            throw error
        } finally {
            connection.disconnect()
        }
        return modelFile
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

    companion object {
        private const val MODEL_NAME = "3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"
        private const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/$MODEL_NAME"
        private const val EXPECTED_SIZE = 39_593_761L
        private const val EXPECTED_SHA256 =
            "1a331345f04805badbb495c775a6ddffcdd1a732567d5ec8b3d5749e3c7a5e4b"
    }
}
