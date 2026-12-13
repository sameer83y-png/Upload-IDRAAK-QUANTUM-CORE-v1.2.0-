package com.idraak.quantum.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A local family voice profile. Raw enrollment audio is never stored. */
internal data class FamilyVoicePermissions(
    // New family members may converse by default; phone actions require explicit Owner approval.
    val openApps: Boolean = false,
    val calls: Boolean = false,
    val alarmsAndReminders: Boolean = false,
    val volumeControl: Boolean = false,
    val conversations: Boolean = true
)

internal data class FamilyVoiceMember(
    val id: String,
    val displayName: String,
    val relationship: String,
    val embedding: FloatArray,
    val permissions: FamilyVoicePermissions = FamilyVoicePermissions(),
    val matchThreshold: Float = DEFAULT_FAMILY_MATCH_THRESHOLD
)

internal class FamilyVoiceProfileStore(context: Context) {
    private val profileFile = File(
        File(context.applicationContext.filesDir, "family_voice"),
        "family_profiles.bin"
    )

    @Synchronized
    fun loadAll(): List<FamilyVoiceMember> {
        recoverInterruptedWrite()
        if (!profileFile.isFile) return emptyList()
        val fileSize = profileFile.length()
        require(fileSize in MIN_FILE_SIZE.toLong()..MAX_FILE_SIZE.toLong()) {
            "Family voice profile file size is invalid."
        }
        val bytes = profileFile.readBytes()
        val ivLength = bytes[0].toInt() and 0xff
        require(ivLength in 12..16 && bytes.size > 1 + ivLength + GCM_TAG_SIZE) {
            "Family voice profile header is invalid."
        }
        val iv = bytes.copyOfRange(1, 1 + ivLength)
        val encrypted = bytes.copyOfRange(1 + ivLength, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val payload = cipher.doFinal(encrypted)
        DataInputStream(ByteArrayInputStream(payload)).use { input ->
            require(input.readInt() == MAGIC) { "Family voice profile format is unsupported." }
            val version = input.readInt()
            require(version in MIN_SUPPORTED_VERSION..VERSION) { "Family voice profile format is unsupported." }
            val count = input.readInt()
            require(count in 0..MAX_MEMBERS) { "Family voice member count is invalid." }
            val members = ArrayList<FamilyVoiceMember>(count)
            repeat(count) {
                val id = input.readUTF()
                val name = input.readUTF()
                val relationship = input.readUTF()
                require(id.length in 1..64 && name.length in 1..48 && relationship.length in 1..32) {
                    "Family voice member details are invalid."
                }
                val embedding = FloatArray(EMBEDDING_DIMENSION) { input.readFloat() }
                require(embedding.all { it.isFinite() }) { "Family voice embedding is invalid." }
                val threshold = if (version >= 3) input.readFloat() else DEFAULT_FAMILY_MATCH_THRESHOLD
                require(threshold.isFinite() && threshold in MIN_FAMILY_MATCH_THRESHOLD..MAX_FAMILY_MATCH_THRESHOLD) {
                    "Family voice match threshold is invalid."
                }
                val flags = if (version >= 2) input.readInt() else DEFAULT_PERMISSION_FLAGS
                require(flags and PERMISSION_FLAGS_MASK.inv() == 0) { "Family voice permissions are invalid." }
                members.add(FamilyVoiceMember(id, name, relationship, embedding, permissionsFromFlags(flags), threshold))
            }
            require(input.available() == 0) { "Family voice profile contains trailing data." }
            return members
        }
    }

    @Synchronized
    fun save(member: FamilyVoiceMember) {
        require(member.id.length in 1..64)
        require(member.displayName.trim().length in 1..48)
        require(member.relationship.trim().length in 1..32)
        require(member.embedding.size == EMBEDDING_DIMENSION && member.embedding.all { it.isFinite() })
        require(member.matchThreshold.isFinite() && member.matchThreshold in MIN_FAMILY_MATCH_THRESHOLD..MAX_FAMILY_MATCH_THRESHOLD)
        val members = loadAll().toMutableList()
        val existingIndex = members.indexOfFirst { it.id == member.id }
        if (existingIndex >= 0) members[existingIndex] = member
        else {
            require(members.size < MAX_MEMBERS) { "Idraak supports up to $MAX_MEMBERS family voice profiles." }
            members.add(member)
        }
        writeAll(members)
    }

    @Synchronized
    fun updatePermissions(memberId: String, permissions: FamilyVoicePermissions): Boolean {
        val members = loadAll().toMutableList()
        val index = members.indexOfFirst { it.id == memberId }
        if (index < 0) return false
        members[index] = members[index].copy(permissions = permissions)
        writeAll(members)
        return true
    }

    @Synchronized
    fun permissionsForMemberId(memberId: String): FamilyVoicePermissions? =
        loadAll().singleOrNull { it.id == memberId }?.permissions

    @Synchronized
    fun remove(memberId: String): Boolean {
        val members = loadAll().toMutableList()
        val removed = members.removeAll { it.id == memberId }
        if (removed) writeAll(members)
        return removed
    }

    private fun writeAll(members: List<FamilyVoiceMember>) {
        recoverInterruptedWrite()
        require(members.size <= MAX_MEMBERS)
        val payloadBytes = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeInt(members.size)
                members.forEach { member ->
                    output.writeUTF(member.id)
                    output.writeUTF(member.displayName.trim())
                    output.writeUTF(member.relationship.trim())
                    member.embedding.forEach(output::writeFloat)
                    output.writeFloat(member.matchThreshold)
                    output.writeInt(permissionFlags(member.permissions))
                }
            }
            bytes.toByteArray()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(payloadBytes)
        val iv = cipher.iv
        require(iv.size in 12..16)
        val parent = profileFile.parentFile ?: error("Family voice directory unavailable.")
        if (!parent.exists() && !parent.mkdirs()) error("Could not create family voice directory.")
        val temporary = temporaryFile
        val backup = backupFile
        if (temporary.exists() && !temporary.delete()) error("Could not clear temporary family profile.")
        if (backup.exists() && !backup.delete()) error("Could not clear family profile backup.")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(byteArrayOf(iv.size.toByte()))
                output.write(iv)
                output.write(encrypted)
                output.fd.sync()
            }
            if (profileFile.exists() && !profileFile.renameTo(backup)) {
                error("Could not preserve previous family profiles.")
            }
            if (!temporary.renameTo(profileFile)) {
                if (backup.exists()) backup.renameTo(profileFile)
                error("Could not save family voice profiles.")
            }
            if (backup.exists()) backup.delete()
        } catch (error: Exception) {
            temporary.delete()
            if (!profileFile.exists() && backup.exists()) backup.renameTo(profileFile)
            throw error
        }
    }

    /** Restore the last complete encrypted file if the process died mid-replacement. */
    private fun recoverInterruptedWrite() {
        if (!profileFile.exists() && backupFile.exists()) {
            if (!backupFile.renameTo(profileFile)) {
                throw IllegalStateException("Could not restore previous family voice profiles.")
            }
        } else if (profileFile.exists() && backupFile.exists()) {
            if (!backupFile.delete()) {
                throw IllegalStateException("Could not clear obsolete family voice profile backup.")
            }
        }
        if (temporaryFile.exists() && !temporaryFile.delete()) {
            throw IllegalStateException("Could not clear incomplete family voice profile.")
        }
    }

    private val temporaryFile: File
        get() = File(profileFile.parentFile, "family_profiles.bin.part")

    private val backupFile: File
        get() = File(profileFile.parentFile, "family_profiles.bin.backup")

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
        private const val KEY_ALIAS = "idraak_family_voice_profiles_v1"
        private const val MAGIC = 0x49444656
        private const val MIN_SUPPORTED_VERSION = 1
        private const val VERSION = 3
        private const val DEFAULT_FAMILY_MATCH_THRESHOLD = 0.6f
        private const val MIN_FAMILY_MATCH_THRESHOLD = 0.50f
        private const val MAX_FAMILY_MATCH_THRESHOLD = 0.85f
        private const val DEFAULT_PERMISSION_FLAGS = 0b1_0000
        private const val PERMISSION_FLAGS_MASK = 0b1_1111
        private const val GCM_TAG_SIZE = 16
        private const val MIN_FILE_SIZE = 1 + 12 + 16 + 12
        // DataOutputStream.writeUTF uses modified UTF-8: each UTF-16 code unit may use 3 bytes.
        // Reserve the full encoded size for all validated ID/name/relationship lengths.
        private const val MAX_FILE_SIZE = 1 + 16 + 16 + 12 + MAX_MEMBERS * (192 + 144 + 96 + EMBEDDING_DIMENSION * 4 + 8)
        private const val MAX_MEMBERS = 8
        private const val EMBEDDING_DIMENSION = 512

        private fun permissionFlags(value: FamilyVoicePermissions): Int =
            (if (value.openApps) 1 else 0) or
                (if (value.calls) 2 else 0) or
                (if (value.alarmsAndReminders) 4 else 0) or
                (if (value.volumeControl) 8 else 0) or
                (if (value.conversations) 16 else 0)

        private fun permissionsFromFlags(flags: Int) = FamilyVoicePermissions(
            openApps = flags and 1 != 0,
            calls = flags and 2 != 0,
            alarmsAndReminders = flags and 4 != 0,
            volumeControl = flags and 8 != 0,
            conversations = flags and 16 != 0
        )
    }
}
