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
 * Stores only the speaker embedding, never the enrollment audio.
 * The profile is encrypted with an Android Keystore AES-GCM key.
 */
internal class OwnerVoiceProfileStore(context: Context) {
    private val profileFile = File(
        File(context.applicationContext.filesDir, "owner_voice"),
        "owner_profile.bin"
    )

    fun hasProfile(): Boolean = try {
        load() != null
    } catch (_: Exception) {
        false
    }

    @Synchronized
    fun save(embedding: FloatArray) {
        require(embedding.size == EMBEDDING_DIMENSION) { "Unexpected owner voice profile dimensions." }
        require(embedding.all { it.isFinite() }) { "Owner voice profile contains invalid values." }

        val payload = ByteBuffer.allocate(8 + embedding.size * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PROFILE_VERSION)
            .putInt(embedding.size)
            .apply { embedding.forEach { putFloat(it) } }
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(payload)
        val iv = cipher.iv
        require(iv.size in 12..16) { "Unexpected profile encryption nonce." }

        profileFile.parentFile?.mkdirs()
        val temporary = File(profileFile.parentFile, "owner_profile.bin.part")
        FileOutputStream(temporary).use { output ->
            output.write(byteArrayOf(iv.size.toByte()))
            output.write(iv)
            output.write(encrypted)
            output.fd.sync()
        }
        if (profileFile.exists() && !profileFile.delete()) {
            temporary.delete()
            throw IllegalStateException("Could not replace the previous owner voice profile.")
        }
        if (!temporary.renameTo(profileFile)) {
            temporary.delete()
            throw IllegalStateException("Could not save the encrypted owner voice profile.")
        }
    }

    @Synchronized
    fun load(): FloatArray? {
        if (!profileFile.isFile) return null
        val bytes = profileFile.readBytes()
        if (bytes.size < 1 + 12 + 16) return null
        val ivLength = bytes[0].toInt() and 0xff
        if (ivLength !in 12..16 || bytes.size <= 1 + ivLength) return null
        val iv = bytes.copyOfRange(1, 1 + ivLength)
        val encrypted = bytes.copyOfRange(1 + ivLength, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val payload = cipher.doFinal(encrypted)
        if (payload.size != 8 + EMBEDDING_DIMENSION * 4) return null
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != PROFILE_VERSION || buffer.int != EMBEDDING_DIMENSION) return null
        return FloatArray(EMBEDDING_DIMENSION) { buffer.float }.takeIf { values ->
            values.all { it.isFinite() }
        }
    }

    @Synchronized
    fun clear() {
        if (profileFile.exists() && !profileFile.delete()) {
            throw IllegalStateException("Could not delete the owner voice profile.")
        }
    }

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
        private const val PROFILE_VERSION = 1
        const val EMBEDDING_DIMENSION = 512
    }
}
