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
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import team159.cc.R
import team159.cc.bg.vpn.VpnScheduler
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Лёгкий foreground-сервис: держит процесс живым, чтобы WebSocket
 * не умирал в фоне и SMS/команды доходили, когда приложение закрыто.
 *
 * API 34+ ограничение: DATA_SYNC и REMOTE_MESSAGING суммарно дают не более ~6 ч
 * на одну «сессию» FGS. По истечении система вызывает onTimeout() (API 35).
 * Мы останавливаемся чисто — WatchdogReceiver перезапустит сервис в течение 5 мин.
 */
class SyncService : Service() {

    companion object {
        private const val CHANNEL_ID = "sync"
        private const val NOTIFICATION_ID = 1
        private const val RESTART_REQUEST_CODE = 0x5343

        fun start(context: Context) {
            try {
                val intent = Intent(context, SyncService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                try { RestartWorker.enqueueNow(context, "sync_fallback") } catch (_: Exception) {}
            }
        }
    }

    private var ticker: ScheduledExecutorService? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Фоновое подключение", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Фоновое подключение активно")
            .setOngoing(true)
            .build()
        // Fix 3: 3-arg startForeground and ServiceInfo.FOREGROUND_SERVICE_TYPE_* require API 29+
        if (Build.VERSION.SDK_INT >= 29) {
            val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            startForeground(NOTIFICATION_ID, notification, fgType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        ticker = Executors.newSingleThreadScheduledExecutor()
        ticker?.scheduleWithFixedDelay(
            { VpnScheduler.tick(this) },
            60, 60, TimeUnit.SECONDS,
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        scheduleImmediateRestart()
        try { AlarmeReceiver.schedule(this) } catch (_: Exception) {}
        try { RestartWorker.enqueueNow(this, "task_removed") } catch (_: Exception) {}
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scheduleImmediateRestart()
        try { RestartWorker.enqueueNow(this, "sync_destroyed") } catch (_: Exception) {}
        try { AlarmeReceiver.schedule(this) } catch (_: Exception) {}
        ticker?.shutdownNow()
        ticker = null
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun scheduleImmediateRestart() {
        try {
            val pi = PendingIntent.getService(
                this,
                RESTART_REQUEST_CODE,
                Intent(this, SyncService::class.java),
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                else PendingIntent.FLAG_ONE_SHOT,
            )
            val am = getSystemService(AlarmManager::class.java) ?: return
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 2_000L, pi)
        } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** API 34: первая версия с лимитом dataSync (~6 ч); вызывает одноаргументную форму. */
    @Suppress("DEPRECATION")
    @RequiresApi(34)
    override fun onTimeout(startId: Int) {
        stopAfterTimeout(startId)
    }

    /** API 35+: двухаргументная форма с типом FGS. */
    @RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopAfterTimeout(startId)
    }

    private fun stopAfterTimeout(startId: Int) {
        // Возврат через WM немедленно — не ждём watchdog (до 5–9 мин офлайна).
        try { RestartWorker.enqueueNow(this, "fgs_timeout") } catch (_: Exception) {}
        // Возврат не должен зависеть только от Doze-окон WorkManager:
        // перевзводим алармы напрямую.
        try { WatchdogReceiver.schedule(this) } catch (_: Exception) {}
        try { AlarmeReceiver.schedule(this) } catch (_: Exception) {}
        ticker?.shutdownNow()
        ticker = null
        stopSelf(startId)
    }
}
