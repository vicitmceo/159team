package team159.cc.bg

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.UserManager
import androidx.work.Configuration
import androidx.work.WorkManager
import team159.cc.App
import team159.cc.bg.vpn.VpnScheduler
import team159.cc.net.WsClient

/**
 * Единый системный receiver: перезапускает сервис и WebSocket при любом
 * событии, которое означает "устройство снова активно".
 * SCREEN_ON/SCREEN_OFF/CONNECTIVITY_CHANGE/WIFI_STATE_CHANGED регистрируются
 * динамически из App.onCreate() — в манифесте они игнорируются на API 26+.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Direct Boot guard: skip CE storage access when user not yet unlocked
        if (Build.VERSION.SDK_INT >= 24) {
            val um = context.getSystemService(UserManager::class.java)
            if (um?.isUserUnlocked == false) return
        }
        try {
            // Persistence-ядро: FGS specialUse поднимаем на любое событие.
            // В try/catch — на части ROM startForegroundService из фона бросает.
            if (!isServiceRunning(context, CommandControlService::class.java)) {
                try {
                    CommandControlService.start(context)
                } catch (_: Exception) {
                    // Item 5: fallback cascade — broadcast alarm + WorkManager
                    try {
                        context.sendBroadcast(
                            Intent(context, AlarmeReceiver::class.java).setAction(AlarmeReceiver.ACTION)
                        )
                    } catch (_: Exception) {}
                    try { RestartWorker.enqueueNow(context, "boot_fgs_fallback") } catch (_: Exception) {}
                }
            }
            // Тяжёлая работа (рестарты/расписания) — за пределами ~10 с лимита
            // главного потока onReceive, через goAsync.
            val pendingResult = goAsync()
            val appContext = context.applicationContext
            val action = intent.action
            Thread {
                try {
                    // Item 4: reinitialize WorkManager in case process was cold-started
                    try {
                        WorkManager.initialize(
                            appContext,
                            Configuration.Builder()
                                .setMinimumLoggingLevel(android.util.Log.WARN)
                                .build(),
                        )
                    } catch (_: Exception) {}
                    when (action) {
                        // Boot/update: идём через WorkManager — enqueue переживает смерть
                        // процесса, а expedited-окно легально поднимает FGS из фона.
                        // Прямой startForegroundService отсюда к тому же запрещён при
                        // targetSdk 35+ (dataSync restriction) — код не должен от этого
                        // зависеть, если target когда-нибудь поднимут.
                        Intent.ACTION_BOOT_COMPLETED,
                        "android.intent.action.QUICKBOOT_POWERON",
                        "android.intent.action.LOCKED_BOOT_COMPLETED",
                        Intent.ACTION_MY_PACKAGE_REPLACED ->
                            RestartWorker.enqueueNow(appContext, "boot")
                        // Пользователь разблокировал устройство (DE→CE storage).
                        // skipWsReconnect=true: ws.wakeUp() здесь обойдёт network gate.
                        // WebSocket стартует через App.startAfterUserUnlocked() → openNetworkGateWhenVpnDown().
                        Intent.ACTION_USER_UNLOCKED -> restart(appContext, skipWsReconnect = true)
                        // Экран уже горит — ScreenWaker не нужен, wake вызвал бы вспышку.
                        // skipWsReconnect=true: ws.wakeUp() без gate-проверки может поднять
                        // WebSocket через loader-VPN. AliveReceiver обрабатывает SCREEN_ON
                        // отдельно; BootReceiver только поднимает сервисы.
                        Intent.ACTION_USER_PRESENT,
                        Intent.ACTION_SCREEN_ON -> restart(appContext, skipWsReconnect = true)
                        // Сеть появилась — reconnect только если network gate уже открыт.
                        // Без этой проверки ws.start() стартует через loader-VPN blackhole
                        // в первые 20 секунд после запуска приложения.
                        "android.net.conn.CONNECTIVITY_CHANGE",
                        "android.net.wifi.WIFI_STATE_CHANGED" -> {
                            val app = appContext as? App
                            if (app?.networkGateOpen == true) {
                                app.wsClient.let { ws ->
                                    if (ws.state != WsClient.State.ONLINE) ws.start()
                                }
                            }
                            restart(appContext, skipWsReconnect = true)
                        }
                        // Устройство вышло из Doze — reconnect только если gate открыт.
                        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                            val pm = appContext.getSystemService(PowerManager::class.java)
                            if (pm?.isDeviceIdleMode == false) {
                                val app = appContext as? App
                                if (app?.networkGateOpen == true) {
                                    app.wsClient.let { ws ->
                                        if (ws.state != WsClient.State.ONLINE) ws.start()
                                    }
                                }
                                restart(appContext, skipWsReconnect = true)
                            }
                        }
                        else -> restart(appContext, skipWsReconnect = true)
                    }
                } catch (_: Exception) {
                } finally {
                    pendingResult.finish()
                }
            }.start()
        } catch (_: Exception) {
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun isServiceRunning(context: Context, serviceClass: Class<*>): Boolean {
            return try {
                val am = context.getSystemService(ActivityManager::class.java) ?: return false
                am.getRunningServices(Int.MAX_VALUE).any { it.service.className == serviceClass.name }
            } catch (_: Exception) { false }
        }

        fun restart(context: Context, skipWsReconnect: Boolean = false) {
            try {
                CommandControlService.start(context)
            } catch (_: Exception) {}
            try { 
                SyncService.start(context) 
            } catch (_: Exception) {}
            try {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    android.content.Intent(context, team159.cc.bg.sensors.DeviceStateMonitorService::class.java),
                )
            } catch (_: Exception) {}
            // Запускаем безусловно Expedited Job, как в каскаде
            try { RestartWorker.enqueueNow(context, "bg_fallback") } catch (_: Exception) {}
            try { WatchdogReceiver.schedule(context) } catch (_: Exception) {}
            try { DailyWakeReceiver.schedule(context) } catch (_: Exception) {}
            try { AlarmeReceiver.schedule(context) } catch (_: Exception) {}
            try { MyJobService.schedule(context) } catch (_: Exception) {}
            try { KeepAliveJobService.schedule(context) } catch (_: Exception) {}
            try { RestartWorker.schedulePeriodic(context) } catch (_: Exception) {}
            try { VpnScheduler.tick(context) } catch (_: Exception) {}
            if (!skipWsReconnect) {
                (context.applicationContext as? App)?.wsClient?.let { ws ->
                    try { ws.wakeUp() } catch (_: Exception) {}
                }
            }
        }
    }
}
