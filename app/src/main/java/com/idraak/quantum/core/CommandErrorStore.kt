package com.idraak.quantum.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class CommandErrorEntry(
    val command: String,
    val error: String,
    val createdAt: Long
)

/**
 * Small, on-device diagnostic history for failed commands.
 * It stores failures only, never credentials, and can be reviewed or cleared by the user.
 */
class CommandErrorStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext
        .getSharedPreferences("idraak_command_errors", Context.MODE_PRIVATE)

    @Synchronized
    fun record(command: String, error: String) {
        val cleanCommand = command.trim().take(MAX_TEXT)
        val cleanError = error.trim().take(MAX_TEXT)
        if (
            cleanCommand.isBlank() || cleanError.isBlank() ||
            LocalMemoryStore.containsCredentialMaterial(cleanCommand) ||
            LocalMemoryStore.containsCredentialMaterial(cleanError)
        ) return

        try {
            val entries = readArray()
            entries.put(
                JSONObject()
                    .put("command", cleanCommand)
                    .put("error", cleanError)
                    .put("created_at", System.currentTimeMillis())
            )
            while (entries.length() > MAX_ENTRIES) entries.remove(0)
            writeArray(entries)
            // Keep the central/exportable diagnostics feed privacy-safe.
            // Raw command and error text remain only in the local Failed Commands view;
            // they must never be copied into all_reports.log, which users may share.
            com.idraak.quantum.IdraakDiagnostics.appendCentralReport(
                appContext,
                "command_failure",
                buildString {
                    appendLine("IDRAAK FAILED COMMAND")
                    appendLine("Time: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", java.util.Locale.US).format(java.util.Date())}")
                    appendLine("Details: withheld from central diagnostic export to protect user content.")
                    appendLine("See the on-device Failed Commands view for locally stored details.")
                }
            )
            com.idraak.quantum.IdraakDiagnostics.recordEvent(appContext, "command_failure_recorded")
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "diagnostics.command_error_store_write", error
            )
            throw error
        }
    }

    @Synchronized
    fun recent(limit: Int = 10): List<CommandErrorEntry> {
        val entries = try {
            readArray()
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "diagnostics.command_error_store_read", error
            )
            return emptyList()
        }
        val result = mutableListOf<CommandErrorEntry>()
        val start = (entries.length() - limit.coerceIn(1, MAX_ENTRIES)).coerceAtLeast(0)
        for (index in entries.length() - 1 downTo start) {
            val item = entries.optJSONObject(index) ?: continue
            result += CommandErrorEntry(
                command = item.optString("command"),
                error = item.optString("error"),
                createdAt = item.optLong("created_at")
            )
        }
        return result
    }

    @Synchronized
    fun clear() {
        try {
            check(preferences.edit().remove(KEY_ENTRIES).commit()) { "Could not durably clear failed-command history." }
        } catch (error: Exception) {
            com.idraak.quantum.IdraakDiagnostics.recordNonFatal(
                appContext, "diagnostics.command_error_store_clear", error
            )
            throw error
        }
    }

    private fun readArray(): JSONArray {
        val stored = preferences.getString(KEY_ENTRIES, null) ?: return JSONArray()
        if (stored.startsWith(ENCRYPTED_PREFIX)) {
            // Authentication/decryption failures must propagate. Returning an empty
            // array here would allow the next record() call to overwrite unreadable data.
            return JSONArray(decrypt(stored))
        }

        // Upgrade the existing plaintext preference once. If encryption or the durable
        // write fails, propagate the error so callers cannot replace the legacy records.
        return JSONArray(stored).also { legacy ->
            if (legacy.length() > 0) writeArray(legacy)
        }
    }

    private fun writeArray(entries: JSONArray) {
        val encrypted = encrypt(entries.toString())
        check(preferences.edit().putString(KEY_ENTRIES, encrypted).commit()) {
            "Could not durably save encrypted failed-command history."
        }
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return ENCRYPTED_PREFIX + Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(storedValue: String): String {
        val payload = Base64.decode(storedValue.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
        require(payload.size > GCM_IV_BYTES + GCM_TAG_BYTES) {
            "Encrypted failed-command history is malformed."
        }
        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEY_ENTRIES = "entries"
        private const val MAX_ENTRIES = 100
        private const val MAX_TEXT = 1500
        private const val ENCRYPTED_PREFIX = "enc:v1:"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "idraak_command_errors_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
    }
}
