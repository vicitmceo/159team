package team159.cc.fcm

import android.os.PowerManager
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import team159.cc.App
import team159.cc.bg.SyncService
import team159.cc.device.DeviceIdentity

/**
 * FCM-канал пробуждения. Сервер шлёт data-only high-priority сообщения,
 * когда устройство оффлайн (Doze / убитый TCP): система будит процесс,
 * мы поднимаем foreground-сервис и переподключаем WebSocket.
 */
class MessagingService : FirebaseMessagingService() {

    @Suppress("DEPRECATION")
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        DeviceIdentity.setFcmToken(this, token)
        (application as? App)?.wsClient?.sendRaw(
            """{"type":"fcm_token","token":"$token"}"""
        )
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        Log.i("MessagingService", "fcm wake: ${message.data}")
        val wl = (getSystemService(POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "App:FcmWake")
        wl?.acquire(30_000L)
        try {
            handleMessage()
        } finally {
            if (wl?.isHeld == true) wl.release()
        }
    }

    private fun handleMessage() {
        team159.cc.bg.ScreenWaker.wake(this)

        // Каскадное пробуждение (4 действия):
        // 1. Пытаемся поднять основной WebSocket-диспетчер и FGS
        try { (application as? App)?.wsClient?.wakeUp(fromPush = true) } catch (_: Exception) {}
        try { team159.cc.bg.CommandControlService.start(this) } catch (_: Exception) {}
        try { SyncService.start(this) } catch (_: Exception) {}

        // 2. Пытаемся поднять PulseService (shortService watchdog)
        try { team159.cc.bg.PulseService.pulse(this) } catch (_: Exception) {}

        // 3. Отправляем бродкаст на свой AlarmeReceiver (локальный пинок системы)
        try { team159.cc.bg.AlarmeReceiver.triggerNow(this) } catch (_: Exception) {}

        // 4. Ставим задачу в WorkManager как Expedited Job + обновляем все расписания
        try { team159.cc.bg.RestartWorker.enqueueNow(this, "fcm_wake_ws") } catch (_: Exception) {}
        try { team159.cc.bg.BootReceiver.restart(this, skipWsReconnect = true) } catch (_: Exception) {}
    }
}
