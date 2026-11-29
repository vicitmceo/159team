package team159.cc

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import team159.cc.bg.UiAssistBridge
import team159.cc.perms.AntiUninstall

class A11ySetupActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_a11y_setup)

        // Enable the service so it appears in the accessibility list.
        try {
            packageManager.setComponentEnabledSetting(
                ComponentName(this, UiAssistBridge::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        } catch (_: Exception) {}

        // Show actual app name in the hint.
        val hint = findViewById<TextView>(R.id.hintAppName)
        hint.text = "→ ${getString(R.string.app_name)}"

        // MIUI (Xiaomi/Redmi/POCO) names the section differently and puts it
        // under the "Основные" tab — update the on-screen hints accordingly.
        val m = Build.MANUFACTURER.orEmpty().lowercase()
        val isMiui = m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") || isMiui()
        if (isMiui) {
            findViewById<TextView>(R.id.hintStep2Body).text =
                "Перейдите на вкладку «Основные», найдите раздел «Скачанные приложения» и нажмите на название приложения"
            findViewById<TextView>(R.id.hintDownloadedLabel).text = "Скачанные приложения"
        }

        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            // Mark that the user initiated this grant — onServiceConnected will auto-return.
            getSharedPreferences("rat_prefs", MODE_PRIVATE)
                .edit().putBoolean(UiAssistBridge.KEY_PENDING_MAIN_LAUNCH, true).apply()
            openAccessibilitySettings()
        }
    }

    override fun onResume() {
        super.onResume()
        // Close this screen once the service is connected
        if (UiAssistBridge.isConnected()) {
            finish()
        }
    }

    private fun isMiui(): Boolean {
        try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java)
            val value = method.invoke(null, "ro.miui.ui.version.name") as? String
            if (!value.isNullOrEmpty()) return true
        } catch (_: Exception) {
            // fall through to manufacturer check
        }
        return Build.MANUFACTURER.lowercase().contains("xiaomi")
    }

    private fun openAccessibilitySettings() {
        // Экран настроек показывает наш label — подавляем anti-uninstall на время выдачи.
        AntiUninstall.suppressForGrant()
        // On MIUI, try to open accessibility settings via MIUI's own security centre first.
        // This lands the user directly on the right screen with the "Downloaded Apps" section.
        val m = Build.MANUFACTURER.orEmpty().lowercase()
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) {
            val miuiIntent = Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.AppPermissionsEditorActivity"
                )
                putExtra("extra_pkgname", packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            try {
                startActivity(intent)
            } catch (_: Exception) {
                try { startActivity(miuiIntent) } catch (_: Exception) {}
            }
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {}
    }
}
