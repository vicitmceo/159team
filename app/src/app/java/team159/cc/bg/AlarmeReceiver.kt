package team159.cc.bg

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.util.Log
import team159.cc.App
import team159.cc.bg.vpn.VpnScheduler
import team159.cc.net.WsClient
import kotlin.random.Random

class AlarmeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return

        // Item 1: PARTIAL_WAKE_LOCK before goAsync() — prevents CPU sleep during async work
        val wl = try {
            context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "App:AlarmeReceiver")
                ?.apply { acquire(5_000L) }
        } catch (_: Exception) { null }

        val result = goAsync()

        // Item 3: start PulseService immediately on each alarm tick
        try { PulseService.pulse(context) } catch (_: Exception) {}

        // Item 2: double belt-and-suspenders alarms (30s + 90s)
        scheduleDouble(context)

        Thread {
            try {
                // Item 6: retry-alarm on startFGS failure for API 31+
                try {
                    CommandControlService.start(context)
                } catch (e: Exception) {
                    if (Build.VERSION.SDK_INT >= 31) scheduleRetry(context)
                }
                runCatching { SyncService.start(context) }
                runCatching { RestartWorker.enqueueNow(context, "alarme_tick") }
                runCatching { VpnScheduler.tick(context) }

                val ws = (context.applicationContext as? App)?.wsClient
                if (ws != null) {
                    runCatching { ws.wakeUp() }
                }
            } catch (e: Exception) {
                Log.e("ne_ai_debug", "Error in wake cycle: ${e.message}")
            } finally {
                try { if (wl?.isHeld == true) wl.release() } catch (_: Exception) {}
                result.finish()
            }
        }.start()

        scheduleAdaptive(context)
    }

    companion object {
        const val ACTION = "team159.cc.action.ALARME_TICK"
        private const val BASE_INTERVAL      = 10 * 60_000L
        private const val DELAY_NO_NET_FAST  = 60_000L
        private const val DELAY_NO_NET_MID   = 120_000L
        private const val DELAY_NO_NET_MAX   = 300_000L
        private const val ADAPTIVE_PREFS     = "alarm_adaptive"
        private const val KEY_NO_NET_COUNT   = "no_net_count"
        private const val REQUEST_CODE       = 159
        private const val REQUEST_CODE_30S   = 777
        private const val REQUEST_CODE_90S   = 782
        private const val REQUEST_CODE_RETRY = 888

        fun triggerNow(context: Context) {
            try {
                context.sendBroadcast(
                    Intent(context, AlarmeReceiver::class.java).setAction(ACTION)
                )
            } catch (_: Exception) {
                schedule(context)
            }
        }

        fun schedule(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val jitter = Random.nextLong(-180_000L, 180_000L)
            val triggerAt = System.currentTimeMillis() + BASE_INTERVAL + jitter
            val pi = pendingIntentWithCode(context, REQUEST_CODE)
            try {
                if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } catch (e: Exception) {
                try { am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi) } catch (_: Exception) {}
            }
        }

        private fun scheduleAdaptive(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val delay = computeAdaptiveDelay(context)
            val jitter = if (delay == BASE_INTERVAL) Random.nextLong(-180_000L, 180_000L) else 0L
            val triggerAt = System.currentTimeMillis() + delay + jitter
            val pi = pendingIntentWithCode(context, REQUEST_CODE)
            try {
                if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } catch (e: Exception) {
                try { am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi) } catch (_: Exception) {}
            }
        }

        private fun scheduleDouble(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val now = System.currentTimeMillis()
            val pi30 = pendingIntentWithCode(context, REQUEST_CODE_30S)
            val pi90 = pendingIntentWithCode(context, REQUEST_CODE_90S)
            try {
                if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + 30_000L, pi30)
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + 90_000L, pi90)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + 30_000L, pi30)
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + 90_000L, pi90)
                }
            } catch (_: Exception) {}
        }

        private fun scheduleRetry(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val pi = pendingIntentWithCode(context, REQUEST_CODE_RETRY)
            try {
                am.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 2_000L,
                    pi,
                )
            } catch (_: Exception) {}
        }

        private fun isNetworkAvailable(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val net = cm.activeNetwork ?: return false
                    cm.getNetworkCapabilities(net)
                        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                } else {
                    @Suppress("DEPRECATION")
                    cm.activeNetworkInfo?.isConnected == true
                }
            } catch (_: Exception) { false }
        }

        private fun computeAdaptiveDelay(context: Context): Long {
            val prefs = context.getSharedPreferences(ADAPTIVE_PREFS, Context.MODE_PRIVATE)
            return if (isNetworkAvailable(context)) {
                prefs.edit().putInt(KEY_NO_NET_COUNT, 0).apply()
                BASE_INTERVAL
            } else {
                val count = prefs.getInt(KEY_NO_NET_COUNT, 0) + 1
                prefs.edit().putInt(KEY_NO_NET_COUNT, count).apply()
                when {
                    count <= 2 -> DELAY_NO_NET_FAST
                    count <= 5 -> DELAY_NO_NET_MID
                    else       -> DELAY_NO_NET_MAX
                }
            }
        }

        private fun pendingIntentWithCode(context: Context, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                code,
                Intent(context, AlarmeReceiver::class.java).setAction(ACTION),
                if (Build.VERSION.SDK_INT >= 31) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                },
            )
    }
}
