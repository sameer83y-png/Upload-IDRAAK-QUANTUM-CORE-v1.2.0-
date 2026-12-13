package com.idraak.quantum.core

import com.idraak.quantum.IdraakDiagnostics

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

class ReminderReceiver : BroadcastReceiver() {
    companion object {
        const val EXTRA_MESSAGE = "com.idraak.quantum.REMINDER_MESSAGE"
        const val EXTRA_ID = "com.idraak.quantum.REMINDER_ID"
        private const val CHANNEL_ID = "idraak_reminders"
        private const val PREFS = "idraak_reminders"
        private const val RECORDS = "scheduled"
        private const val MAX_REMINDER_LENGTH = 500
        private const val REMINDER_KEY_ALIAS = "idraak_reminder_messages_v1"

        @Synchronized
        fun schedule(context: Context, triggerAtMillis: Long, message: String) {
            val cleanMessage = message.trim()
            require(cleanMessage.isNotEmpty()) { "Reminder text cannot be empty." }
            require(triggerAtMillis > 0L) { "Reminder time must be a positive timestamp." }
            require(cleanMessage.length <= MAX_REMINDER_LENGTH) {
                "Reminder text must be $MAX_REMINDER_LENGTH characters or fewer."
            }
            require(!LocalMemoryStore.containsCredentialMaterial(cleanMessage)) {
                "Passwords, PINs, one-time codes, API keys, and access tokens cannot be saved in reminders."
            }
            try {
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val records = prefs.getStringSet(RECORDS, emptySet()).orEmpty().toMutableSet()
                // PendingIntent identity is based on its request code, not its extras.
                // A millisecond timestamp can collide when two reminders are created quickly.
                val id = ReminderIdPolicy.nextId(records) {
                    java.util.UUID.randomUUID().hashCode() and Int.MAX_VALUE
                }
                val encryptedMessage = encryptStoredMessage(cleanMessage)
                records.add("$id|$triggerAtMillis|$encryptedMessage")
                check(prefs.edit().putStringSet(RECORDS, records).commit()) {
                    "Could not durably save the reminder before scheduling its alarm."
                }
                // Persist first: if Android kills the process after this point, boot or
                // permission recovery can still re-arm the reminder from its encrypted record.
                scheduleStored(appContext, id, triggerAtMillis, cleanMessage)
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(context.applicationContext, "reminders.schedule", error)
                throw error
            }
        }

        private fun scheduleStored(context: Context, id: Int, triggerAtMillis: Long, message: String) {
            val intent = Intent(context, ReminderReceiver::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_MESSAGE, message)
            val pending = PendingIntent.getBroadcast(
                context, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis.coerceAtLeast(System.currentTimeMillis() + 1000L),
                pending
            )
        }

        @Synchronized
        fun restorePending(context: Context) {
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val records = prefs.getStringSet(RECORDS, emptySet()).orEmpty().toList()
            val invalidRecords = mutableSetOf<String>()
            val migratedRecords = mutableMapOf<String, String>()

            for (record in records) {
                val parts = record.split("|", limit = 3)
                if (parts.size != 3) {
                    invalidRecords += record
                    IdraakDiagnostics.recordNonFatal(appContext, "reminders.restore_record", IllegalArgumentException("Invalid reminder record format."))
                    continue
                }
                val id = parts[0].toIntOrNull()?.takeIf { it > 0 }
                if (id == null) {
                    invalidRecords += record
                    IdraakDiagnostics.recordNonFatal(appContext, "reminders.restore_record", IllegalArgumentException("Invalid reminder ID."))
                    continue
                }
                val trigger = parts[1].toLongOrNull()?.takeIf { it > 0L }
                if (trigger == null) {
                    invalidRecords += record
                    IdraakDiagnostics.recordNonFatal(appContext, "reminders.restore_record", IllegalArgumentException("Invalid reminder time."))
                    continue
                }
                val decoded = try {
                    decodeStoredMessage(parts[2])
                } catch (error: Exception) {
                    // Do not delete an encrypted reminder merely because Android Keystore
                    // is temporarily unavailable or the key cannot currently be opened.
                    // Keep the original record for a later recovery attempt; only records
                    // with independently invalid IDs/timestamps are safe to prune here.
                    IdraakDiagnostics.recordNonFatal(appContext, "reminders.restore_decode", error)
                    continue
                }
                val message = decoded.first
                if (decoded.second) {
                    // Migrate legacy Base64-only records to Android Keystore AES-GCM.
                    try {
                        migratedRecords[record] = "$id|$trigger|${encryptStoredMessage(message)}"
                    } catch (error: Exception) {
                        IdraakDiagnostics.recordNonFatal(appContext, "reminders.migrate_encryption", error)
                        continue
                    }
                }
                if (message.isBlank() ||
                    message.length > MAX_REMINDER_LENGTH ||
                    LocalMemoryStore.containsCredentialMaterial(message)
                ) {
                    invalidRecords += record
                    IdraakDiagnostics.recordEvent(appContext, "reminders.restore_rejected_unsafe_record")
                    continue
                }
                try {
                    scheduleStored(appContext, id, trigger, message)
                } catch (error: Exception) {
                    // Keep a valid record when Android temporarily refuses to schedule it.
                    IdraakDiagnostics.recordNonFatal(appContext, "reminders.restore_schedule", error)
                }
            }

            if (invalidRecords.isNotEmpty() || migratedRecords.isNotEmpty()) {
                try {
                    // Re-read before writing so reminders added during recovery are preserved.
                    val latest = prefs.getStringSet(RECORDS, emptySet()).orEmpty()
                    val remaining = latest.filterNot { it in invalidRecords }
                        .map { migratedRecords[it] ?: it }
                        .toSet()
                    check(prefs.edit().putStringSet(RECORDS, remaining).commit()) {
                        "Could not durably save reminder recovery changes."
                    }
                    if (invalidRecords.isNotEmpty()) {
                        IdraakDiagnostics.recordEvent(appContext, "reminders.invalid_records_pruned")
                    }
                    if (migratedRecords.isNotEmpty()) {
                        IdraakDiagnostics.recordEvent(appContext, "reminders.legacy_records_encrypted")
                    }
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(appContext, "reminders.prune_or_migrate_records", error)
                }
            }
        }

        private fun encryptStoredMessage(message: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, reminderEncryptionKey())
            val iv = cipher.iv
            require(iv.size in 12..16) { "Unexpected reminder encryption nonce." }
            val encrypted = cipher.doFinal(message.toByteArray(Charsets.UTF_8))
            val payload = byteArrayOf(iv.size.toByte()) + iv + encrypted
            return "enc:" + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
        }

        /** Returns the message and whether the record used the legacy plaintext encoding. */
        private fun decodeStoredMessage(value: String): Pair<String, Boolean> {
            if (!value.startsWith("enc:")) {
                val legacy = String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
                return legacy to true
            }
            val payload = Base64.getUrlDecoder().decode(value.removePrefix("enc:"))
            require(payload.isNotEmpty()) { "Reminder encrypted record is empty." }
            val ivLength = payload[0].toInt() and 0xff
            require(ivLength in 12..16 && payload.size > 1 + ivLength + 16) {
                "Reminder encrypted record header is invalid."
            }
            val iv = payload.copyOfRange(1, 1 + ivLength)
            val encrypted = payload.copyOfRange(1 + ivLength, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, reminderEncryptionKey(), GCMParameterSpec(128, iv))
            return String(cipher.doFinal(encrypted), Charsets.UTF_8) to false
        }

        private fun reminderEncryptionKey(): SecretKey {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keyStore.getKey(REMINDER_KEY_ALIAS, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    REMINDER_KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            return generator.generateKey()
        }

        @Synchronized
        private fun removeStored(context: Context, id: Int) {
            try {
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val records = prefs.getStringSet(RECORDS, emptySet()).orEmpty()
                    .filterNot { it.substringBefore("|").toIntOrNull() == id }
                    .toSet()
                check(prefs.edit().putStringSet(RECORDS, records).commit()) {
                    "Could not durably remove the delivered reminder record."
                }
            } catch (error: Exception) {
                IdraakDiagnostics.recordNonFatal(context.applicationContext, "reminders.remove_stored", error)
                throw error
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            // Restore reminders first. On the user's Android 9 device, resume the
            // explicitly enabled foreground voice service after a reboot as well.
            ReminderPermissionRecovery.restorePendingIfAllowed(context)
            val preferences = context.getSharedPreferences("idraak_settings", Context.MODE_PRIVATE)
            val voiceEnabled = preferences.getBoolean("voice_background_enabled", false)
            val microphoneGranted =
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val ownerProfileAvailable = OwnerVoiceProfileStore(context).hasProfile()
            val notificationPermissionRequired = Build.VERSION.SDK_INT >= 33
            val notificationGranted = !notificationPermissionRequired ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (VoiceBackgroundPolicy.shouldResumeAfterBoot(
                    apiLevel = Build.VERSION.SDK_INT,
                    enabled = voiceEnabled,
                    microphoneGranted = microphoneGranted,
                    ownerProfileAvailable = ownerProfileAvailable,
                    notificationPermissionRequired = notificationPermissionRequired,
                    notificationGranted = notificationGranted,
                    notificationVisible = IdraakWakeWordService.canShowForegroundNotification(context)
                )
            ) {
                try {
                    val serviceIntent = Intent(context, IdraakWakeWordService::class.java)
                        .setAction(IdraakWakeWordService.ACTION_START)
                    context.startForegroundService(serviceIntent)
                } catch (error: Exception) {
                    IdraakDiagnostics.recordNonFatal(
                        context.applicationContext,
                        "voice.boot_resume",
                        error
                    )
                }
            }
            return
        }
        val id = intent.getIntExtra(EXTRA_ID, 0)
        val message = intent.getStringExtra(EXTRA_MESSAGE)?.takeIf { it.isNotBlank() }
            ?: "آپ کی یاد دہانی کا وقت ہو گیا ہے۔"
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            IdraakDiagnostics.recordEvent(context.applicationContext, "expected_reminder_notification_permission_missing")
            return
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Idraak reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        )
        // Android may silently drop notifications when app notifications or this
        // channel are disabled. Keep the reminder persisted so it can be re-armed
        // after the user enables notifications instead of losing it as "delivered".
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            IdraakDiagnostics.recordEvent(
                context.applicationContext,
                "expected_reminder_notifications_disabled"
            )
            return
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context, id, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Idraak Reminder")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Idraak Reminder")
                    .setContentText("آپ کی ایک یاد دہانی ہے۔")
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .build()
            )
            .setAutoCancel(true)
        if (contentIntent != null) builder.setContentIntent(contentIntent)
        try {
            manager.notify(id, builder.build())
            // Remove the persisted reminder only after Android accepts its notification.
            removeStored(context, id)
        } catch (_: SecurityException) {
            IdraakDiagnostics.recordEvent(context.applicationContext, "expected_reminder_notification_permission_denied")
            // Keep it persisted so it can be restored after notification permission is granted.
        } catch (error: Exception) {
            // A malformed notification or platform delivery failure must be
            // recorded without crashing the BroadcastReceiver process.
            IdraakDiagnostics.recordNonFatal(
                context.applicationContext,
                "reminders.notification_delivery",
                error
            )
        }
    }
}
