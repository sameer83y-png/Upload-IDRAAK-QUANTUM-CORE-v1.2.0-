package com.idraak.quantum

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.idraak.quantum.core.ScreenCaptureService

/** Owns the one-time Android consent flow; consent is never saved or silently reused. */
class ScreenCaptureConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        } else {
            requestScreenCaptureConsent()
        }
    }

    private fun requestScreenCaptureConsent() {
        ensureCaptureNotificationChannel()
        val channelEnabled = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .getNotificationChannel("idraak_screen_capture")?.importance != NotificationManager.IMPORTANCE_NONE
        } else true
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled() || !channelEnabled) {
            Toast.makeText(this, "Screen capture needs Idraak's visible notification. Enable notifications, then try again.", Toast.LENGTH_LONG).show()
            try {
                val settingsIntent = if (Build.VERSION.SDK_INT >= 26) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:$packageName"))
                }
                startActivity(settingsIntent)
            } catch (_: Exception) { }
            finish()
            return
        }
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_SCREEN_CAPTURE)
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.consent", error)
            Toast.makeText(this, "Android screen-capture permission could not be opened.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun ensureCaptureNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel("idraak_screen_capture") == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    "idraak_screen_capture",
                    "Screen understanding",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Visible notification while Idraak screen capture is active."
                    setShowBadge(false)
                }
            )
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_SCREEN_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            IdraakDiagnostics.recordEvent(applicationContext, "screen_capture_consent_denied")
            Toast.makeText(this, "Screen understanding was not started.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        try {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
            Toast.makeText(this, "Screen understanding started. Stop it from the ongoing notification.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "screen_capture.start_service", error)
            Toast.makeText(this, "Screen capture could not start. Try again from Settings.", Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            requestScreenCaptureConsent()
        } else {
            Toast.makeText(this, "Notification permission is required to show capture status.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 7410
        private const val REQUEST_SCREEN_CAPTURE = 7411
    }
}
