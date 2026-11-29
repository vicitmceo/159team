package team159.cc.bg

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * Вендорские экраны управления фоновой работой/батареей.
 * Автозапуск не дублируем — он уже в [BackgroundKeeper.openAutostartSettings].
 */
object ROMCompatibility {

    /** Открывает вендорский экран батареи/фонового режима; fallback —
     *  системный экран «Игнорировать оптимизацию батареи».
     *  Возвращает false, если не открылось ничего. */
    fun openBatterySettings(context: Context): Boolean {
        val intents = vendorBatteryIntents() +
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: Exception) {
            }
        }
        return false
    }

    /** Экран автозапуска — переиспользуем существующую реализацию BackgroundKeeper. */
    fun openAutostartSettings(context: Context): Boolean =
        BackgroundKeeper.openAutostartSettings(context)

    private fun vendorBatteryIntents(): List<Intent> {
        val m = Build.MANUFACTURER.lowercase()
        fun comp(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> listOf(
                comp("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
                comp("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
            )
            m.contains("huawei") || m.contains("honor") -> listOf(
                comp("com.huawei.systemmanager", "com.huawei.systemmanager.power.ui.HwPowerManagerActivity"),
                comp("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            )
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> listOf(
                comp("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerConsumptionActivity"),
                comp("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            )
            m.contains("vivo") -> listOf(
                comp("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
                comp("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"),
            )
            m.contains("samsung") -> listOf(
                comp("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                comp("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            )
            else -> emptyList()
        }
    }
}
