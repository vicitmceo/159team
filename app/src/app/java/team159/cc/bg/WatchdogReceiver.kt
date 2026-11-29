package team159.cc.bg

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import team159.cc.App
import team159.cc.bg.vpn.VpnScheduler
import team159.cc.net.WsClient

/**
 * Watchdog: будит процесс каждые ~5 минут даже в Doze
 * (setAndAllowWhileIdle работает без разрешений).
 * Если WebSocket не онлайн — переподключаем. Также тикаем VPN-планировщик.
 *
 * Ветвление по SDK: exact-alarms на API 31+ требуют SCHEDULE_EXACT_ALARM;
 * если его нет — используем неточный аларм (система может отложить, это ок).
 */
class WatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // Перепланировка первой строкой: исключение ниже не должно
        // обрывать цепочку оживления.
        schedule(context)
        try {
            val ws = (context.applicationContext as? App)?.wsClient
            if (ws != null && ws.state != WsClient.State.ONLINE) {
                // Без сети экран не будим: просыпания каждые 5 мин при мёртвом
                // интернете — это расход батареи, за который OEM-сторожа
                // (Nubia/MIUI) делают force-stop. Reconnect поднимется сам
                // из network-callback'а, когда сеть появится.
                // Fix 4: also gate ws.start() on network availability
                if (hasNetwork(context)) {
                    ScreenWaker.wakeIfOff(context)
                    ws.start()
                }
            }
            try { 
                SyncService.start(context) 
            } catch (e: Exception) {
                try { RestartWorker.enqueueNow(context, "watchdog_fallback") } catch (_: Exception) {}
            }
            try { VpnScheduler.tick(context) } catch (_: Exception) {}
            // OEM-прошивки иногда снимают enabled-флаг с a11y/notif компонентов
            // (не путать с отзывом доступа) — возвращаем идемпотентно.
            try { team159.cc.perms.Perms.enableComponents(context) } catch (_: Exception) {}
        } catch (_: Exception) {
        }
    }

    private fun hasNetwork(context: Context): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private const val INTERVAL_MS = 5 * 60_000L

        fun schedule(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val triggerAt = System.currentTimeMillis() + INTERVAL_MS
            val pi = pendingIntent(context)
            try {
                if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } catch (_: Exception) {
                // SecurityException или OEM-сбой — уходим на неточный аларм,
                // в худшем случае просто пропускаем тик, но не крашим.
                try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) } catch (_: Exception) {}
            }
        }

        private fun pendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, WatchdogReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
