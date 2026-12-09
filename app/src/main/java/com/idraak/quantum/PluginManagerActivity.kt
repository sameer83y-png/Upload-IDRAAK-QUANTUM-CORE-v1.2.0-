package com.idraak.quantum

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ActivityNotFoundException
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.text.InputType
import androidx.fragment.app.FragmentActivity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.idraak.quantum.core.AppPluginRegistry

/**
 * User-approved app connector registry.
 *
 * A connection records the user's choice to make an installed app available
 * to Idraak's app-launch/share workflows. It does not install or execute
 * third-party plugin code and does not bypass Android permissions.
 */
class PluginManagerActivity : FragmentActivity() {
    private var screenAuthorized = false
    private var reauthenticationRequired = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screenAuthorized = !com.idraak.quantum.core.AppLockManager(this).isEnabled()
        if (screenAuthorized) render() else showUnlockScreen()
    }

    override fun onResume() {
        super.onResume()
        if (reauthenticationRequired && com.idraak.quantum.core.AppLockManager(this).isEnabled()) {
            reauthenticationRequired = false
            screenAuthorized = false
            showUnlockScreen()
        }
    }

    override fun onStop() {
        if (screenAuthorized && !isFinishing && com.idraak.quantum.core.AppLockManager(this).isEnabled()) {
            reauthenticationRequired = true
            screenAuthorized = false
        }
        super.onStop()
    }

    private fun showUnlockScreen() {
        screenAuthorized = false
        val manager = com.idraak.quantum.core.AppLockManager(this)
        if (!manager.isEnabled()) {
            screenAuthorized = true
            render()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            setBackgroundColor(getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getInt("background", Color.rgb(5, 10, 23)))
        }
        root.addView(TextView(this).apply {
            text = "PRIVATE APP CONNECTORS"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(getSharedPreferences("idraak_settings", MODE_PRIVATE)
                .getInt("accent", Color.rgb(67, 218, 255)))
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "نجی ایپ کنیکٹرز کھولنے کے لیے اپنا ایپ پاس ورڈ درج کریں"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(0), dp(14), dp(0), dp(18))
        }, matchWrap())
        val password = EditText(this).apply {
            hint = "App password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        root.addView(password, matchWrap())
        val status = TextView(this).apply {
            setTextColor(Color.rgb(255, 130, 130))
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(10), dp(0), dp(4))
        }
        root.addView(status, matchWrap())
        root.addView(Button(this).apply {
            text = "UNLOCK"
            setOnClickListener {
                val entered = password.text.toString().toCharArray()
                val valid = try { manager.verify(entered) }
                finally { entered.fill(0.toChar()) }
                if (valid) {
                    screenAuthorized = true
                    render()
                } else {
                    password.text.clear()
                    status.text = "پاس ورڈ درست نہیں۔ دوبارہ کوشش کریں۔"
                }
            }
        }, matchWrap().apply { topMargin = dp(12) })
        root.addView(Button(this).apply {
            text = "BACK"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = dp(10) })
        setContentView(root)
    }
    private val connectedPackages: Set<String>
        get() = AppPluginRegistry.connectedPackages(this)

    private fun render() {
        val background = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getInt("background", Color.rgb(5, 10, 23))
        val accent = getSharedPreferences("idraak_settings", MODE_PRIVATE)
            .getInt("accent", Color.rgb(67, 218, 255))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
            setBackgroundColor(background)
        }
        content.addView(TextView(this).apply {
            text = "IDRAAK APP PLUGINS"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(accent)
        }, matchWrap())
        content.addView(TextView(this).apply {
            text = "HYBRID CONNECTOR MANAGER"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(dp(0), dp(6), dp(0), dp(18))
        }, matchWrap())
        content.addView(TextView(this).apply {
            text = "Idraak will discover launchable apps on this phone. Tap CONNECT and approve each app yourself. A connection makes the app available to Idraak's supported Android launch/share workflows. Accessibility remains the fallback for visible controls when you enable it."
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.rgb(22, 34, 54))
        }, matchWrap())
        content.addView(TextView(this).apply {
            text = "SECURITY: This does not install third-party code, read private app data, or grant hidden permissions. Direct app features work only when that app exposes a supported Android integration. Android confirmation and app restrictions still apply."
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), dp(12), dp(4), dp(18))
        }, matchWrap())

        val apps = try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            packageManager.queryIntentActivities(launcherIntent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
        } catch (error: Exception) {
            IdraakDiagnostics.recordNonFatal(applicationContext, "plugins.app_discovery", error)
            emptyList()
        }

        if (apps.isEmpty()) {
            content.addView(TextView(this).apply {
                text = "No launchable apps were found."
                setTextColor(Color.WHITE)
                textSize = 14f
            }, matchWrap())
        } else {
            content.addView(TextView(this).apply {
                text = "DISCOVERED APPS  •  ${apps.size}"
                textSize = 14f
                setTextColor(accent)
                setPadding(dp(0), dp(8), dp(0), dp(10))
            }, matchWrap())
            apps.forEach { info ->
                val appName = info.loadLabel(packageManager).toString()
                val appPackage = info.activityInfo.packageName
                val isConnected = connectedPackages.contains(appPackage)
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setBackgroundColor(Color.rgb(18, 29, 47))
                }
                card.addView(TextView(this).apply {
                    text = appName
                    textSize = 15f
                    setTextColor(Color.WHITE)
                }, matchWrap())
                card.addView(TextView(this).apply {
                    text = appPackage + if (isConnected) "\nCONNECTED" else "\nNot connected"
                    textSize = 10f
                    setTextColor(if (isConnected) accent else Color.LTGRAY)
                    setPadding(dp(0), dp(3), dp(0), dp(5))
                }, matchWrap())
                val canShareText = AppPluginRegistry.supportsTextShare(this, appPackage)
                val canOpenWebLinks = AppPluginRegistry.supportsWebLinks(this, appPackage)
                card.addView(TextView(this).apply {
                    text = buildString {
                        append("ANDROID CAPABILITIES: LAUNCH")
                        if (canShareText) append(" • TEXT SHARE")
                        if (canOpenWebLinks) append(" • WEB LINKS")
                        if (!canShareText && !canOpenWebLinks) append(" • NO EXTRA INTENT FOUND")
                    }
                    textSize = 10f
                    setTextColor(if (canShareText || canOpenWebLinks) accent else Color.LTGRAY)
                    setPadding(dp(0), dp(3), dp(0), dp(7))
                }, matchWrap())
                card.addView(Button(this).apply {
                    text = if (isConnected) "DISCONNECT" else "CONNECT"
                    setOnClickListener {
                        if (isConnected) confirmDisconnect(appName, appPackage)
                        else confirmConnect(appName, appPackage)
                    }
                }, matchWrap())
                if (isConnected) {
                    card.addView(Button(this).apply {
                        text = "OPEN $appName"
                        setOnClickListener {
                            val launch = packageManager.getLaunchIntentForPackage(appPackage)
                            if (launch != null) {
                                try {
                                    startActivity(launch)
                                } catch (_: ActivityNotFoundException) {
                                    IdraakDiagnostics.recordEvent(
                                        applicationContext,
                                        "expected_plugin_launch_target_unavailable"
                                    )
                                    toast("Android could not open $appName.")
                                } catch (error: Exception) {
                                    IdraakDiagnostics.recordNonFatal(
                                        applicationContext,
                                        "plugins.app_launch",
                                        error
                                    )
                                    toast("Android could not open $appName.")
                                }
                            } else {
                                IdraakDiagnostics.recordEvent(
                                    applicationContext,
                                    "expected_plugin_launch_target_unavailable"
                                )
                                toast("No launch action is available for $appName.")
                            }
                        }
                    }, matchWrap().apply { topMargin = dp(4) })
                }
                content.addView(card, matchWrap().apply { topMargin = dp(8) })
            }
        }

        content.addView(Button(this).apply {
            text = "BACK TO SETTINGS"
            setOnClickListener { finish() }
        }, matchWrap().apply { topMargin = dp(18) })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        setContentView(scroll)
    }

    private fun confirmConnect(appName: String, appPackage: String) {
        AlertDialog.Builder(this)
            .setTitle("Connect $appName?")
            .setMessage("Allow Idraak to add $appName to your personal app connector list? Idraak will use only supported Android app entry points. This does not grant access to private data or enable hidden actions.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("CONNECT") { _, _ ->
                AppPluginRegistry.connect(this, appPackage)
                toast("$appName connected.")
                render()
            }
            .show()
    }

    private fun confirmDisconnect(appName: String, appPackage: String) {
        AlertDialog.Builder(this)
            .setTitle("Disconnect $appName?")
            .setMessage("Remove this app from Idraak's connector list? You can connect it again later.")
            .setNegativeButton("KEEP", null)
            .setPositiveButton("DISCONNECT") { _, _ ->
                AppPluginRegistry.disconnect(this, appPackage)
                toast("$appName disconnected.")
                render()
            }
            .show()
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

}
