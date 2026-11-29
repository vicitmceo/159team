package team159.cc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.FileInputStream


class DataSyncService : VpnService() {

    companion object {
        const val ACTION_STOP = "team159.cc.action.SYNC_UPDATE"
        private const val TAG = "SyncSvc"
        private const val CHANNEL_ID = "sync"
        private const val NOTIF_ID = 1
        private const val SELF_STOP_MS = 10 * 60_000L
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    private val stopHandler = Handler(Looper.getMainLooper())
    private val selfStopRunnable = Runnable {
        stopVpn()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        startForegroundWithNotification()
        stopHandler.removeCallbacks(selfStopRunnable)
        stopHandler.postDelayed(selfStopRunnable, SELF_STOP_MS)
        if (vpnInterface == null) {
            val fd = Builder()
                .setSession(getString(R.string.app_name))
                .addAddress("10.0.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addAddress("fd00::2", 128)
                .addRoute("::", 0)
                .addDnsServer("10.0.0.1")
                .addDnsServer("fd00::1")
                .setBlocking(false)
                .establish()
            if (fd == null) {
                Log.e(TAG, "establish failed")
                stopSelf()
                return START_NOT_STICKY
            }
            vpnInterface = fd
            startDrain(fd)
        }
        return START_NOT_STICKY
    }

    private fun startDrain(fd: ParcelFileDescriptor) {
        drainThread = Thread {
            try {
                val input = FileInputStream(fd.fileDescriptor)
                val buffer = ByteArray(2048)
                while (input.read(buffer) != -1) { }
            } catch (_: Exception) { }
        }.apply {
            isDaemon = true
            name = "sync-io"
            start()
        }
    }

    override fun onRevoke() { stopVpn() }

    override fun onDestroy() {
        stopHandler.removeCallbacks(selfStopRunnable)
        closeInterface()
        super.onDestroy()
    }

    private fun stopVpn() {
        closeInterface()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeInterface() {
        drainThread?.interrupt()
        drainThread = null
        try { vpnInterface?.close() } catch (_: Exception) { }
        vpnInterface = null
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        try {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN),
            )
        } catch (_: Exception) { }
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Активно")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }
}
