package team159.cc.bg

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import team159.cc.App
import team159.cc.bg.vpn.VpnScheduler
import java.util.Calendar
import java.util.TimeZone

/**
 * Ежедневный алярм в 00:15 и 12:15 по Москве.
 * Дополняет WatchdogReceiver (5 мин) — гарантирует подъём в ночное окно,
 * когда aggressive doze MIUI/Samsung давит короткие аляры.
 */
class DailyWakeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 00:15 МСК — экран почти наверняка выключен; пробуждаем только если так.
        try { ScreenWaker.wakeIfOff(context) } catch (_: Exception) {}
        try { VpnScheduler.tick(context) } catch (_: Exception) {}
        (context.applicationContext as? App)?.wsClient?.let { ws ->
            if (ws.state != team159.cc.net.WsClient.State.ONLINE) {
                try { ws.start() } catch (_: Exception) {}
            }
        }
        try { CommandControlService.start(context) } catch (_: Exception) {}
        try { SyncService.start(context) } catch (_: Exception) {}
        WatchdogReceiver.schedule(context)
        schedule(context)
    }

    companion object {
        private val MOSCOW_TZ = TimeZone.getTimeZone("Europe/Moscow")

        fun schedule(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val triggerAt = nextTriggerMillis()
            val pi = pendingIntent(context)
            try {
                if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } catch (_: Exception) {
                // Нет exact-alarms или OEM-сбой — неточный аларм, иначе no-op.
                try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) } catch (_: Exception) {}
            }
        }

        private fun nextTriggerMillis(): Long {
            val now = System.currentTimeMillis()
            val candidates = listOf(0 to 15, 12 to 15).map { (h, m) ->
                Calendar.getInstance(MOSCOW_TZ).apply {
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, m)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
                }.timeInMillis
            }
            return candidates.min()
        }

        private fun pendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                42,
                Intent(context, DailyWakeReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
