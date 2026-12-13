package com.idraak.quantum.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores only the speaker embedding and enrollment-consistency threshold, never raw audio.
 * The profile is encrypted with an Android Keystore AES-GCM key.
 */
internal data class CalibratedOwnerVoiceProfile(
    val embedding: FloatArray,
    val matchThreshold: Float
)

internal class OwnerVoiceProfileStore(context: Context) {
    private val profileFile = File(
        File(context.applicationContext.filesDir, "owner_voice"),
        "owner_profile.bin"
    )

    /** File presence is separate from successful decryption: corrupted profiles must fail closed. */
    @Synchronized
    fun hasStoredProfile(): Boolean = profileFile.exists() || backupFile.exists()

    fun hasProfile(): Boolean = try {
        load() != null
    } catch (_: Exception) {
        false
    }

    @Synchronized
    fun save(embedding: FloatArray, matchThreshold: Float = DEFAULT_MATCH_THRESHOLD) {
        recoverInterruptedWrite()
        require(embedding.size == EMBEDDING_DIMENSION) { "Unexpected owner voice profile dimensions." }
        require(embedding.all { it.isFinite() }) { "Owner voice profile contains invalid values." }
        require(matchThreshold.isFinite() && matchThreshold in MIN_MATCH_THRESHOLD..MAX_MATCH_THRESHOLD) {
            "Owner voice calibration threshold is invalid."
        }

        val payload = ByteBuffer.allocate(PROFILE_PAYLOAD_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PROFILE_VERSION)
            .putInt(embedding.size)
            .putFloat(matchThreshold)
            .apply { embedding.forEach { putFloat(it) } }
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(payload)
        val iv = cipher.iv
        require(iv.size in 12..16) { "Unexpected profile encryption nonce." }

        val parent = profileFile.parentFile
            ?: throw IllegalStateException("Owner voice profile directory is unavailable.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Could not create the owner voice profile directory.")
        }
        val temporary = temporaryFile
        val backup = backupFile
        if (temporary.exists() && !temporary.delete()) {
            throw IllegalStateException("Could not clear the temporary owner voice profile.")
        }
        if (backup.exists() && !backup.delete()) {
            throw IllegalStateException("Could not clear the previous profile backup.")
        }

        try {
            FileOutputStream(temporary).use { output ->
                output.write(byteArrayOf(iv.size.toByte()))
                output.write(iv)
                output.write(encrypted)
                output.fd.sync()
            }

            // Keep the existing enrolled profile recoverable until the new encrypted
            // profile has been fully written and moved into place.
            if (profileFile.exists() && !profileFile.renameTo(backup)) {
                throw IllegalStateException("Could not preserve the previous owner voice profile.")
            }
            if (!temporary.renameTo(profileFile)) {
                if (backup.exists() && !backup.renameTo(profileFile)) {
                    throw IllegalStateException("New profile save failed and the previous profile could not be restored.")
                }
                throw IllegalStateException("Could not save the encrypted owner voice profile.")
            }
            if (backup.exists()) backup.delete()
        } catch (error: Exception) {
            temporary.delete()
            if (!profileFile.exists() && backup.exists()) backup.renameTo(profileFile)
            throw error
        }
    }

    @Synchronized
    fun load(): FloatArray? = loadCalibrated()?.embedding

    @Synchronized
    fun loadCalibrated(): CalibratedOwnerVoiceProfile? {
        recoverInterruptedWrite()
        if (!profileFile.isFile) return null
        val bytes = profileFile.readBytes()
        if (bytes.size !in MIN_ENCRYPTED_FILE_SIZE..MAX_ENCRYPTED_FILE_SIZE) return null
        val ivLength = bytes[0].toInt() and 0xff
        if (ivLength !in 12..16 || bytes.size <= 1 + ivLength + GCM_TAG_SIZE) return null
        val iv = bytes.copyOfRange(1, 1 + ivLength)
        val encrypted = bytes.copyOfRange(1 + ivLength, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val payload = cipher.doFinal(encrypted)
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val version = buffer.int
        if (version !in MIN_SUPPORTED_PROFILE_VERSION..PROFILE_VERSION ||
            buffer.int != EMBEDDING_DIMENSION
        ) return null
        // Version 1 profiles used a fixed threshold. Read them safely and upgrade on
        // the next explicit owner re-enrollment without discarding the existing profile.
        val threshold = if (version >= 2) buffer.float else DEFAULT_MATCH_THRESHOLD
        if (!threshold.isFinite() || threshold !in MIN_MATCH_THRESHOLD..MAX_MATCH_THRESHOLD) return null
        if (buffer.remaining() != EMBEDDING_DIMENSION * 4) return null
        val embedding = FloatArray(EMBEDDING_DIMENSION) { buffer.float }
        if (!embedding.all { it.isFinite() }) return null
        return CalibratedOwnerVoiceProfile(embedding, threshold)
    }

    @Synchronized
    fun clear() {
        listOf(profileFile, backupFile, temporaryFile).forEach { file ->
            if (file.exists() && !file.delete()) {
                throw IllegalStateException("Could not delete the owner voice profile data.")
            }
        }
    }

    /** Recover the previous complete profile if the process died during replacement. */
    private fun recoverInterruptedWrite() {
        if (!profileFile.exists() && backupFile.exists()) {
            if (!backupFile.renameTo(profileFile)) {
                throw IllegalStateException("Could not restore the previous owner voice profile.")
            }
        } else if (profileFile.exists() && backupFile.exists()) {
            if (!backupFile.delete()) {
                throw IllegalStateException("Could not clear the obsolete owner voice profile backup.")
            }
        }
        if (temporaryFile.exists() && !temporaryFile.delete()) {
            throw IllegalStateException("Could not clear the incomplete owner voice profile.")
        }
    }

    private val temporaryFile: File
        get() = File(profileFile.parentFile, "owner_profile.bin.part")

    private val backupFile: File
        get() = File(profileFile.parentFile, "owner_profile.bin.backup")

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "idraak_owner_voice_profile_v1"
        private const val MIN_SUPPORTED_PROFILE_VERSION = 1
        private const val PROFILE_VERSION = 2
        const val EMBEDDING_DIMENSION = 512
        private const val PROFILE_PAYLOAD_SIZE = 12 + EMBEDDING_DIMENSION * 4
        private const val LEGACY_PROFILE_PAYLOAD_SIZE = 8 + EMBEDDING_DIMENSION * 4
        private const val GCM_TAG_SIZE = 16
        private const val MIN_ENCRYPTED_FILE_SIZE = 1 + 12 + LEGACY_PROFILE_PAYLOAD_SIZE + GCM_TAG_SIZE
        private const val MAX_ENCRYPTED_FILE_SIZE = 1 + 16 + PROFILE_PAYLOAD_SIZE + GCM_TAG_SIZE
        private const val DEFAULT_MATCH_THRESHOLD = 0.6f
        private const val MIN_MATCH_THRESHOLD = 0.55f
        private const val MAX_MATCH_THRESHOLD = 0.85f
    }
}
