package team159.cc.bg

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import team159.cc.App
import team159.cc.R
import team159.cc.net.WsClient

/**
 * Основной foreground-сервис управления (persistence-слой).
 *  — START_STICKY: система пересоздаёт сервис после убийства процесса;
 *  — FGS типа specialUse (API 34+) — без 6-часового лимита dataSync;
 *  — PARTIAL_WAKE_LOCK "App:NetworkSync" с таймаутом 30 мин, перезахват на тиках;
 *  — гарантирует, что WebSocket из App поднят;
 *  — динамически регистрирует AliveReceiver (страховка к регистрации из App).
 */
class CommandControlService : Service() {

    companion object {
        private const val CHANNEL_ID = "cmd_control"
        private const val NOTIFICATION_ID = 3
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L
        private const val TICK_SEC = 60L
        private const val RESTART_REQUEST_CODE = 0x4343

        @Volatile var isRunning = false
            private set

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, CommandControlService::class.java),
                )
            } catch (e: Exception) {
                try { RestartWorker.enqueueNow(context, "cmd_fallback") } catch (_: Exception) {}
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var aliveReceiver: AliveReceiver? = null
    private var ticker: java.util.concurrent.ScheduledExecutorService? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        acquireWakeLock()
        acquireWifiLock()
        goForeground()
        ensureWsClient()
        registerAliveReceiver()
        MotionTrigger.start(this)
        NativeDaemon.ensure(this)
        NativeDaemon.beat(this)
        try { KeepAliveManager.engage(this) } catch (_: Exception) {}
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, team159.cc.bg.sensors.DeviceStateMonitorService::class.java),
            )
        } catch (_: Exception) {}
        // Собственный минутный тикер: SyncService (dataSync) система гасит после
        // ~6 ч, а этот FGS — specialUse, лимита нет. Здесь: перезахват wakelock,
        // проверка WS и тик VPN-планировщика — якоря не зависят друг от друга.
        val t = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        ticker = t
        t.scheduleWithFixedDelay({
            try {
                acquireWakeLock()
                NativeDaemon.beat(this)
                ensureWsClient()
                team159.cc.bg.vpn.VpnScheduler.tick(this)
                team159.cc.perms.Perms.enableComponents(this)
            } catch (_: Exception) {
            }
        }, TICK_SEC, TICK_SEC, java.util.concurrent.TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        acquireWakeLock()
        ensureWsClient()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        scheduleImmediateRestart()
        try { AlarmeReceiver.schedule(this) } catch (_: Exception) {}
        try { RestartWorker.enqueueNow(this, "task_removed") } catch (_: Exception) {}
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        scheduleImmediateRestart()
        try { RestartWorker.enqueueNow(this, "ccs_destroyed") } catch (_: Exception) {}
        try { AlarmeReceiver.schedule(this) } catch (_: Exception) {}
        try { KeepAliveManager.releaseAll(this) } catch (_: Exception) {}
        NativeDaemon.stop()
        MotionTrigger.stop(this)
        try { stopService(Intent(this, team159.cc.bg.sensors.DeviceStateMonitorService::class.java)) } catch (_: Exception) {}
        ticker?.shutdownNow()
        ticker = null
        aliveReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
        }
        aliveReceiver = null
        wakeLock?.let {
            try { if (it.isHeld) it.release() } catch (_: Exception) {}
        }
        wakeLock = null
        wifiLock?.let {
            try { if (it.isHeld) it.release() } catch (_: Exception) {}
        }
        wifiLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun scheduleImmediateRestart() {
        try {
            val pi = PendingIntent.getService(
                this,
                RESTART_REQUEST_CODE,
                Intent(this, CommandControlService::class.java),
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                else PendingIntent.FLAG_ONE_SHOT,
            )
            val am = getSystemService(AlarmManager::class.java) ?: return
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 2_000L, pi)
        } catch (_: Exception) {}
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "App:NetworkSync")
        }
        wakeLock?.let {
            try {
                // Release+acquire — продлеваем окно на рабочем тике.
                if (it.isHeld) it.release()
                it.acquire(WAKE_LOCK_TIMEOUT_MS)
            } catch (_: Exception) {
            }
        }
    }

    private fun acquireWifiLock() {
        if (wifiLock != null) return
        try {
            val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return
            val lockType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockType, "App:WsKeepAlive").also { it.acquire() }
        } catch (_: Exception) {}
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Фоновое управление", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("0")
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIFICATION_ID, notification) } catch (_: Exception) {}
        }
    }

    private fun ensureWsClient() {
        val app = application as? App ?: return
        // Пока гейт закрыт (VPN loader'а ещё жив) — WS не трогаем,
        // его поднимет App.openNetworkGateWhenVpnDown().
        if (!app.networkGateOpen) return
        if (app.wsClient.state != WsClient.State.ONLINE) {
            try { app.wsClient.start() } catch (_: Exception) {}
        }
    }

    private fun registerAliveReceiver() {
        if (aliveReceiver != null) return
        try {
            val receiver = AliveReceiver()
            ContextCompat.registerReceiver(
                this,
                receiver,
                AliveReceiver.intentFilter(),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            aliveReceiver = receiver
        } catch (_: Exception) {
        }
    }
}
