package team159.cc.bg

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay
import team159.cc.App
import java.util.concurrent.atomic.AtomicLong
import team159.cc.R
import team159.cc.bg.vpn.VpnScheduler
import team159.cc.net.WsClient
import java.util.concurrent.TimeUnit

class RestartWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        try { setForeground(createForegroundInfo()) } catch (_: Exception) {}
        val ctx = applicationContext
        ensureMasterIsRunning(ctx)
        try { SyncService.start(ctx) } catch (_: Exception) {}
        WatchdogReceiver.schedule(ctx)
        DailyWakeReceiver.schedule(ctx)
        scheduleRepeatingAlarm(ctx)
        try { VpnScheduler.tick(ctx) } catch (_: Exception) {}
        (ctx as? App)?.wsClient?.let { ws ->
            if (ws.state != WsClient.State.ONLINE) ws.start()
        }
        return Result.success()
    }

    private fun scheduleRepeatingAlarm(context: Context) {
        try {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                context, 1001,
                Intent(context, AlarmeReceiver::class.java).setAction(AlarmeReceiver.ACTION),
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                else PendingIntent.FLAG_UPDATE_CURRENT,
            )
            @Suppress("DEPRECATION")
            am.setRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3 * 60_000L, 3 * 60_000L, pi)
        } catch (_: Exception) {}
    }

    private suspend fun ensureMasterIsRunning(context: Context) {
        if (!CommandControlService.isRunning) {
            delay(1_500L)
            try { CommandControlService.start(context) } catch (_: Exception) {}
        }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        val channelId = "restart_worker_ch"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(channelId) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(channelId, "", NotificationManager.IMPORTANCE_MIN)
                )
            }
        }
        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notif)
        }
    }

    companion object {
        private const val UNIQUE_NOW   = "restart_now"
        private const val UNIQUE_PULSE = "bg_pulse"
        private const val NOTIF_ID     = 783

        private val lastEnqueueMs = AtomicLong(0L)
        private const val DEBOUNCE_MS = 3_000L

        fun enqueueNow(context: Context, reason: String) {
            val now = System.currentTimeMillis()
            // Дебаунс: не более одного REPLACE каждые 3 секунды, чтобы burst-вызовы не создавали шторм отмен
            val prev = lastEnqueueMs.getAndUpdate { last ->
                if (now - last >= DEBOUNCE_MS) now else last
            }
            if (now - prev < DEBOUNCE_MS) return
            val req = OneTimeWorkRequestBuilder<RestartWorker>()
                .setInputData(Data.Builder().putString("reason", reason).build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            // KEEP instead of REPLACE: if a worker is already running/queued, let it finish.
            // REPLACE cancels the current worker (WorkerWrapper interrupted), forces WorkManager
            // to write a cancellation to its Room DB on the main thread, and causes dropped
            // frames. The work performed by RestartWorker is idempotent, so running the
            // existing instance is equivalent to starting a fresh one.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.KEEP, req)
        }

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<RestartWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_PULSE, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
