package team159.cc.bg.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import team159.cc.App
import team159.cc.R
import team159.cc.net.WsClient

/**
 * VPN-пульс с adj-логикой (удержание process importance).
 *
 * Пока туннель поднят, сервис уходит в foreground (specialUse, без 6-часового
 * лимита dataSync) — процесс получает perceptible/foreground adj и не попадает
 * под LMK/freezer/OEM-чистку cached-процессов. Иконка-ключ при этом гаснет
 * сразу после остановки туннеля.
 *
 * Длительность удержания адаптивная, переоценка каждые 15 с:
 *  — WS онлайн и экран горит  → пульс ~5 с (короткий, как раньше);
 *  — экран выключен           → до 30 с;
 *  — нет сети или WS оффлайн  → держим НЕПРЕРЫВНО: именно это окно опасно —
 *    без якоря процесс уходит в cached и снимается через несколько минут
 *    после пропадания интернета. Foreground + живой туннель = высокий adj,
 *    пока связь не вернётся.
 *
 * Нет consent'а (prepare != null): отключаем VPN через планировщик
 * и возвращаем START_NOT_STICKY — иначе система бесконечно пересоздаёт
 * сервис с null-intent, который снова попадает в startTunnel.
 */
class MainVpnService : VpnService() {

    companion object {
        const val ACTION_START   = "team159.cc.vpn.START"
        const val ACTION_RESTART = "team159.cc.vpn.RESTART"
        const val ACTION_STOP    = "team159.cc.vpn.STOP"

        private const val CHANNEL_ID = "vpn_pulse"
        private const val NOTIFICATION_ID = 7

        private const val HOLD_ONLINE_MS = 5_000L
        private const val HOLD_SCREEN_OFF_MS = 30_000L
        private const val HOLD_TICK_MS = 15_000L
        private const val HOLD_FOREVER = Long.MAX_VALUE

        @Volatile
        var running: Boolean = false
            private set

        // Set by VpnScheduler.setEnabled(false) to cancel a mid-flight startTunnel().
        @Volatile
        var pendingStop: Boolean = false
    }

    private var tun: ParcelFileDescriptor? = null
    private var foreground = false
    private var tunnelStartedAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    /**
     * Переоценка каждые 15 с: туннель и foreground-adj живут, пока якорь нужен
     * (оффлайн / WS в разрыве / экран погас). Как только связь восстановлена
     * и вышли за минимальное удержание — гасим, иконка-ключ пропадает.
     */
    private val holdTick = object : Runnable {
        override fun run() {
            if (!running) return
            val upMs = System.currentTimeMillis() - tunnelStartedAt
            if (upMs >= computeHoldMs()) {
                stopTunnel()
                stopSelf()
            } else {
                handler.postDelayed(this, HOLD_TICK_MS)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                pendingStop = false
                stopTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                stopTunnel()
                startTunnel()
            }
            else -> if (!running) startTunnel()
        }
        // Если startTunnel завершился без consent → running=false, stopSelf уже вызван.
        // START_NOT_STICKY: система не будет пересоздавать сервис автоматически.
        return if (running) START_STICKY else START_NOT_STICKY
    }

    private fun startTunnel() {
        handler.removeCallbacks(holdTick)
        if (pendingStop) {
            pendingStop = false
            running = false
            stopSelf()
            return
        }
        if (prepare(this) != null) {
            // Consent не выдан или отозван — ломаем цикл перезапусков.
            VpnScheduler.setEnabled(this, false)
            stopSelf()
            return
        }
        try {
            tun?.close()
            tun = Builder()
                .setSession("159")
                .addAddress("10.159.0.2", 32)
                .addRoute("10.159.0.0", 24)
                .setBlocking(false)
                .establish()
            running = tun != null
            if (running) {
                team159.cc.diag.TestService.log("vpn_tunnel_established", mapOf(
                    "addr" to "10.159.0.2/32", "route" to "10.159.0.0/24"
                ))
                VpnScheduler.markConnected(this)
                goForeground()
                tunnelStartedAt = System.currentTimeMillis()
                val first = computeHoldMs()
                handler.postDelayed(holdTick, minOf(first, HOLD_TICK_MS))
            } else {
                stopSelf()
            }
        } catch (_: Exception) {
            running = false
            stopSelf()
        }
    }

    private fun stopTunnel() {
        team159.cc.diag.TestService.log("vpn_tunnel_stopped", emptyMap())
        handler.removeCallbacks(holdTick)
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        running = false
        if (foreground) {
            foreground = false
            try {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {}
        }
    }

    /**
     * Сколько держать туннель и foreground-adj. HOLD_FOREVER = держим
     * непрерывно (нет сети или WS в разрыве) — переоценка идёт по holdTick.
     */
    private fun computeHoldMs(): Long {
        if (!hasNetwork()) return HOLD_FOREVER
        val wsOnline = (application as? App)?.wsClient?.state == WsClient.State.ONLINE
        if (!wsOnline) return HOLD_FOREVER
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isInteractive) return HOLD_SCREEN_OFF_MS
        return HOLD_ONLINE_MS
    }

    private fun hasNetwork(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun goForeground() {
        if (foreground) return
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Сеть", NotificationManager.IMPORTANCE_MIN)
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Сетевое подключение активно")
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foreground = true
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    override fun onRevoke() {
        VpnScheduler.setEnabled(this, false)
        stopTunnel()
        // External VPN took over our slot. Acquire a wake lock so the scheduler thread
        // stays alive for network reconnect, then prod the WS client to reconnect.
        try { team159.cc.bg.KeepAliveManager.engage(this) } catch (_: Exception) {}
        try { (applicationContext as? team159.cc.App)?.wsClient?.wakeUp() } catch (_: Exception) {}
        stopSelf()
        super.onRevoke()
    }
}
