package team159.cc.bg.vpn

import android.content.Context
import android.content.Intent
import team159.cc.telemetry.Telemetry
import java.util.Calendar
import java.util.TimeZone

/**
 * Планировщик VPN: держит туннель поднятым и переподключает его
 *  — каждые 30 минут обычно;
 *  — каждые 15 минут в ночное окно 21:00–08:00 (МСК).
 * Тики приходят из SyncService (каждую минуту), SyncAdapter (~15 минут)
 * и BootReceiver.
 */
object VpnScheduler {

    private const val PREFS = "vpn_store"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_CONNECT = "last_connect"

    private const val DAY_INTERVAL_MIN = 30L
    private const val NIGHT_INTERVAL_MIN = 15L

    private val MOSCOW_TZ: TimeZone = TimeZone.getTimeZone("Europe/Moscow")

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) {
            // Сбрасываем флаг, оставшийся от прошлого выключения: иначе
            // startTunnel() отменит старт, а tick() не повторит его целый
            // интервал из-за только что вызванного markConnected().
            MainVpnService.pendingStop = false
            markConnected(context)
            startVpn(context)
        } else {
            // Set the flag so startTunnel() bails immediately if the service is mid-start.
            MainVpnService.pendingStop = true
            if (MainVpnService.running) {
                try {
                    context.startService(Intent(context, MainVpnService::class.java).setAction(MainVpnService.ACTION_STOP))
                } catch (_: Exception) {}
            }
        }
    }

    fun markConnected(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_CONNECT, System.currentTimeMillis()).apply()
    }

    fun currentIntervalMinutes(): Long =
        if (isNightMsk()) NIGHT_INTERVAL_MIN else DAY_INTERVAL_MIN

    fun isNightMsk(): Boolean {
        val hour = Calendar.getInstance(MOSCOW_TZ).get(Calendar.HOUR_OF_DAY)
        return hour >= 21 || hour < 8
    }

    /**
     * Вызывается по тикерам; решает, пора ли (пере)подключать VPN.
     *
     * ВАЖНО: elapsed-проверка выполняется независимо от running.
     * Без неё pulse-модель (autoStop через 5 с) вырождалась в непрерывный
     * рестарт: running=false → startVpn без ожидания → иконка мигает каждую
     * минуту, батарея тает.
     */
    fun tick(context: Context) {
        if (!isEnabled(context)) return
        if (Telemetry.isEco(context)) return
        val last = prefs(context).getLong(KEY_LAST_CONNECT, 0L)
        val elapsed = System.currentTimeMillis() - last
        if (elapsed < currentIntervalMinutes() * 60_000L) return
        if (MainVpnService.running) {
            try {
                context.startService(
                    Intent(context, MainVpnService::class.java).setAction(MainVpnService.ACTION_RESTART)
                )
            } catch (_: Exception) {}
        } else {
            startVpn(context)
        }
    }

    private fun startVpn(context: Context) {
        try {
            context.startService(Intent(context, MainVpnService::class.java).setAction(MainVpnService.ACTION_START))
        } catch (_: Exception) {}
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
