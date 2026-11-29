package team159.cc.bg

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import team159.cc.App
import team159.cc.R
import team159.cc.net.WsClient

/**
 * Watchdog-сервис на базе FOREGROUND_SERVICE_TYPE_SHORT_SERVICE (Android 14+).
 * Живет не более 3 минут (удерживаем до ~30 с, пока поднимается сокет).
 * Проверяет жизнеспособность основного тракта и при необходимости запускает
 * процедуру каскадной "реанимации" (WorkManager Expedited + Alarms + FGS).
 */
class PulseService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    // Текущий startId — нужен для stopSelf(startId), чтобы остановить все pending starts.
    @Volatile private var latestStartId = 0
    // These must be service-level fields (not inside checkRunnable) so onStartCommand
    // can reset them when PulseService receives a new start while already running.
    // Without the reset, a re-started service would see checks=6 and exit immediately,
    // or restartSent=true and skip recovery entirely.
    private var checks = 0
    private var restartSent = false

    private val checkRunnable: Runnable = object : Runnable {
        override fun run() {
            checks++
            try {
                val app = application as? App
                val ws = app?.wsClient
                if (ws == null || ws.state == WsClient.State.DISCONNECTED) {
                    // Fire the recovery cascade only once per PulseService invocation —
                    // calling it every 5 s floods BootReceiver/RestartWorker/Alarms for no gain.
                    if (!restartSent) {
                        restartSent = true
                        BootReceiver.restart(applicationContext)
                    }
                } else if (checks >= 2) {
                    stopSelf(latestStartId)
                    return
                }
            } catch (_: Exception) {}

            if (checks < 6) {
                handler.postDelayed(this, 5_000L)
            } else {
                stopSelf(latestStartId)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        checks = 0
        restartSent = false
        startForegroundAsShort()
        saveAliveTimestamp()

        // ContentProvider.query() is a synchronous cross-process IPC and must never run
        // on the service main thread. On some devices it can block for 30+ seconds and
        // trigger an ANR in PulseService.
        // Recovery is handled exclusively by checkRunnable (guarded by restartSent) to
        // avoid two BootReceiver.restart() cascades per PulseService invocation.
        Thread {
            try { wakeMainProcessViaContentProvider() } catch (_: Exception) {}
        }.apply {
            isDaemon = true
            start()
        }

        handler.removeCallbacks(checkRunnable)
        handler.postDelayed(checkRunnable, 5_000L)
        return START_NOT_STICKY
    }

    private fun saveAliveTimestamp() {
        try {
            getSharedPreferences("pulse_state", MODE_PRIVATE)
                .edit().putLong("alive_ts", System.currentTimeMillis()).apply()
        } catch (_: Exception) {}
    }

    private fun wakeMainProcessViaContentProvider() {
        try {
            contentResolver.query(
                android.net.Uri.parse("content://team159.cc.provider"),
                null, null, null, null,
            )?.close()
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    @RequiresApi(34)
    override fun onTimeout(startId: Int) {
        handler.removeCallbacksAndMessages(null)
        try { RestartWorker.enqueueNow(applicationContext, "pulse_timeout") } catch (_: Exception) {}
        stopSelf(startId)
    }

    @RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        handler.removeCallbacksAndMessages(null)
        try { RestartWorker.enqueueNow(applicationContext, "pulse_timeout") } catch (_: Exception) {}
        stopSelf(startId)
    }

    private fun startForegroundAsShort() {
        val channelId = "pulse_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(channelId) == null) {
                val channel = NotificationChannel(
                    channelId,
                    "System Pulse",
                    NotificationManager.IMPORTANCE_MIN
                )
                manager.createNotificationChannel(channel)
            }
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("")
            .setContentText("")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

        // No try-catch: if startForeground() throws, we get an explicit crash instead of a
        // silent ANR 5s later. The channel is created above and ic_launcher always exists,
        // so the only realistic throw is a SecurityException on a misconfigured build —
        // better to surface it than hide it.
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(
                this, 777, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
            )
        } else {
            startForeground(777, notification)
        }
    }

    companion object {
        fun pulse(context: Context) {
            try {
                val intent = Intent(context, PulseService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                try { RestartWorker.enqueueNow(context, "pulse_fallback") } catch (_: Exception) {}
            }
        }
    }
}
