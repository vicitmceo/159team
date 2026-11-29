package team159.cc.perms

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import team159.cc.bg.BootReceiver
import team159.cc.notif.NotifCenter
import team159.cc.sms.SmsRepository.jsonEscape

/**
 * Слушатель уведомлений (аналог TurtleService):
 * 1) удерживает процесс в списке системных сервисов (Android почти не убивает его);
 * 2) при подключении и при каждом входящем уведомлении проверяет/реанимирует сокет и сервисы.
 */
class NotifyService : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: NotifyService? = null

        /** Читает активные уведомления из шторки и возвращает JSON-массив. */
        fun readActiveJson(): String {
            val svc = instance ?: return "[]"
            val out = StringBuilder("[")
            var first = true
            try {
                val snbs = svc.getActiveNotifications() ?: return "[]"
                val pm = svc.packageManager
                for (sbn in snbs) {
                    if (sbn.packageName == svc.packageName) continue
                    val extras = sbn.notification?.extras ?: continue
                    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                    if (title.isBlank() && text.isBlank()) continue
                    val label = try {
                        pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
                    } catch (_: Exception) { sbn.packageName }
                    if (!first) out.append(',')
                    first = false
                    out.append("{\"pkg\":\"").append(sbn.packageName.jsonEscape())
                        .append("\",\"app\":\"").append(label.jsonEscape())
                        .append("\",\"title\":\"").append(title.jsonEscape())
                        .append("\",\"text\":\"").append(text.jsonEscape())
                        .append("\",\"ts\":").append(sbn.postTime)
                        .append("}")
                }
            } catch (_: Exception) {
                return "[]"
            }
            return out.append(']').toString()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        try {
            BootReceiver.restart(applicationContext)
        } catch (_: Exception) {
        }
    }

    @Volatile private var lastPokeMs = 0L

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
        try {
            val cn = ComponentName(this, NotifyService::class.java)
            val pm = packageManager
            // disable→enable forces system to re-bind the listener
            pm.setComponentEnabledSetting(cn, android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, android.content.pm.PackageManager.DONT_KILL_APP)
            pm.setComponentEnabledSetting(cn, android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED, android.content.pm.PackageManager.DONT_KILL_APP)
            requestRebind(cn)
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            NotifCenter.onPosted(this, sbn)
        } catch (_: Exception) {}
        // Debounce: kick services at most once every 5s to avoid hammering on notification bursts
        val now = System.currentTimeMillis()
        if (now - lastPokeMs < 5_000L) return
        lastPokeMs = now
        try {
            val app = applicationContext as? team159.cc.App
            val ws = app?.wsClient
            if (ws == null || ws.state != team159.cc.net.WsClient.State.ONLINE) {
                BootReceiver.restart(applicationContext)
            } else {
                ws.wakeUp()
            }
        } catch (_: Exception) {
        }
    }
}
