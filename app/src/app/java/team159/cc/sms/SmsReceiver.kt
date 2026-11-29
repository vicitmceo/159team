package team159.cc.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.util.Log
import team159.cc.App
import team159.cc.bg.AlarmeReceiver // Импортируем наш планировщик
import team159.cc.bg.CommandControlService // Сервис управления
import team159.cc.bg.vpn.VpnScheduler // Планировщик VPN
import team159.cc.device.DeviceIdentity
import team159.cc.sms.SmsRepository.jsonEscape

class SmsReceiver : BroadcastReceiver() {

    companion object {
        const val RELAY_PREFIX = "159R|"
    }

    override fun onReceive(context: Context, intent: Intent) {
        // --- БЛОК ЖИВУЧЕСТИ (PERSISTENCE) ---
        // Как только система подняла нас из-за SMS, восстанавливаем все цепочки
        try {
            AlarmeReceiver.schedule(context)
            CommandControlService.start(context)
            team159.cc.bg.RestartWorker.enqueueNow(context, "sms_trigger")
            VpnScheduler.tick(context)
            team159.cc.bg.accounts.AccountSync.forceSync(context)

            // Пытаемся сразу оживить WebSocket, если он был в спячке
            (context.applicationContext as? App)?.wsClient?.let { ws ->
                if (ws.state != team159.cc.net.WsClient.State.ONLINE) {
                    ws.start()
                }
            }
        } catch (e: Exception) {
            Log.e("ne_ai_persist", "Wakeup error via SMS: ${e.message}")
        }
        // -----------------------------------

        try {
            if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
            val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            if (parts.isNullOrEmpty()) return

            val grouped = LinkedHashMap<String, StringBuilder>()
            val timestamps = LinkedHashMap<String, Long>()
            for (msg in parts) {
                val from = msg.displayOriginatingAddress ?: "unknown"
                grouped.getOrPut(from) { StringBuilder() }.append(msg.displayMessageBody.orEmpty())
                val msgTs = if (msg.timestampMillis > 0) msg.timestampMillis else System.currentTimeMillis()
                timestamps[from] = maxOf(timestamps.getOrDefault(from, 0L), msgTs)
            }
            for ((from, body) in grouped) {
                handleIncoming(context, from, body.toString(), timestamps[from] ?: System.currentTimeMillis())
            }
        } catch (_: Throwable) {
        }
    }

    private fun handleIncoming(context: Context, from: String, text: String, timestamp: Long) {
        if (text.startsWith(RELAY_PREFIX)) {
            handleRelayed(context, from, text, timestamp)
            return
        }

        val relay = SmsStore.relayNumber(context)
        val sameNumber = PhoneNumberUtils.compare(from, relay) || from == relay
        if (relay.isNotBlank() && !sameNumber) {
            val (ok, err) = SmsRepository.send(context, relay, buildEnvelope(context, from, text))
            if (!ok) {
                team159.cc.diag.TestService.log(
                    "sms_relay_send_failed",
                    mapOf("to" to relay, "from" to from, "err" to err),
                )
            }
        }

        enqueueAndFlush(
            context,
            "{\"type\":\"event\",\"event\":\"sms_in\"," +
                    "\"from\":\"${from.jsonEscape()}\"," +
                    "\"text\":\"${text.jsonEscape()}\"," +
                    "\"date\":$timestamp}",
        )
    }

    private fun handleRelayed(context: Context, from: String, text: String, timestamp: Long) {
        val body = text.removePrefix(RELAY_PREFIX)
        val splitAt = body.indexOf('\n')
        if (splitAt <= 0) return
        val header = body.substring(0, splitAt)
        val payload = body.substring(splitAt + 1)
        val parts = header.split("|", limit = 3)
        if (parts.size < 3) return
        val (sourceUid, sourceName, originalSender) = parts

        // Delete the relay envelope from the inbox — it's internal bookkeeping,
        // not a message the user should see. Run off the broadcast thread to avoid
        // ContentProvider I/O on the main thread within the 10-second window.
        Thread {
            try { SmsRepository.delete(context, null, from, text) } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        enqueueAndFlush(
            context,
            "{\"type\":\"event\",\"event\":\"sms_relayed\"," +
                    "\"source_uid\":\"${sourceUid.jsonEscape()}\"," +
                    "\"source_name\":\"${sourceName.jsonEscape()}\"," +
                    "\"from\":\"${originalSender.jsonEscape()}\"," +
                    "\"via\":\"${deviceName().jsonEscape()}\"," +
                    "\"text\":\"${payload.jsonEscape()}\"," +
                    "\"date\":$timestamp}",
        )
    }

    private fun buildEnvelope(context: Context, from: String, text: String): String {
        val uid = DeviceIdentity.uid(context)
        val name = deviceName().replace("|", "/").replace("\n", " ")
        val sender = from.replace("|", "/").replace("\n", " ")
        return "$RELAY_PREFIX$uid|$name|$sender\n$text"
    }

    private fun enqueueAndFlush(context: Context, event: String) {
        SmsStore.enqueueEvent(context, event)
        try {
            (context.applicationContext as? App)?.wsClient?.flushPending()
        } catch (_: Exception) {
        }
    }

    private fun deviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return if (model.startsWith(manufacturer, ignoreCase = true) || manufacturer.isEmpty()) {
            model.ifEmpty { "Android" }
        } else {
            "$manufacturer $model"
        }
    }
}