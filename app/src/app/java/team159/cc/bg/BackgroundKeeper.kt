package team159.cc.bg

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Механики выживания в фоне:
 *  — исключение из оптимизации батареи (Doze/App Standby);
 *  — OEM-автозапуск (Xiaomi/POCO, Oppo/Realme, Vivo, Huawei/Honor, Samsung) —
 *    у этих вендоров система убивает фоновые процессы без «Автозапуска».
 */
object BackgroundKeeper {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * На MIUI ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS открывает страницу потребления,
     * а не «Контроль активности». Для Xiaomi открываем HiddenAppsConfigActivity напрямую.
     */
    fun batterySettingsIntent(context: Context): Intent {
        val m = Build.MANUFACTURER.lowercase()
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) {
            val label = try {
                context.applicationInfo.loadLabel(context.packageManager).toString()
            } catch (_: Exception) { context.packageName }
            val miui = Intent().apply {
                component = ComponentName(
                    "com.miui.powerkeeper",
                    "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                )
                putExtra("package_name", context.packageName)
                putExtra("package_label", label)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (miui.resolveActivity(context.packageManager) != null) return miui
        }
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
    }

    fun ignoreBatteryOptimizationsIntent(context: Context): Intent =
        batterySettingsIntent(context)

    /** Производители с агрессивным менеджментом фоновых процессов. */
    fun isAggressiveOem(): Boolean {
        val m = Build.MANUFACTURER.lowercase()
        return listOf("xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "huawei", "honor")
            .any { m.contains(it) }
    }

    fun manufacturerName(): String =
        Build.MANUFACTURER.replaceFirstChar { it.uppercase() }

    /**
     * Интенты на экран «Автозапуск» для известных прошивок.
     * Порядок — от наиболее вероятного к запасным; первый разрешаемый и открывается.
     */
    private fun autostartIntents(context: Context): List<Intent> {
        val m = Build.MANUFACTURER.lowercase()
        val intents = mutableListOf<Intent>()
        fun comp(pkg: String, cls: String) =
            Intent().setComponent(ComponentName(pkg, cls))

        when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> {
                intents += comp("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                intents += Intent("miui.intent.action.OP_AUTO_START")
                    .addCategory(Intent.CATEGORY_DEFAULT)
            }
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> {
                intents += comp("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                intents += comp("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")
                intents += comp("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")
            }
            m.contains("vivo") -> {
                intents += comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                intents += comp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
            }
            m.contains("huawei") || m.contains("honor") -> {
                intents += comp("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                intents += comp("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")
            }
            m.contains("samsung") -> {
                intents += comp("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")
                intents += comp("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
            }
        }
        // Универсальный запасной вариант — экран настроек нашего приложения.
        intents += Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
        return intents
    }

    /** Открывает экран автозапуска. Возвращает false, если не нашлось ни одного экрана. */
    fun openAutostartSettings(context: Context): Boolean {
        for (intent in autostartIntents(context)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) != null) {
                return try {
                    context.startActivity(intent)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
        return false
    }
}
