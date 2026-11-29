package team159.cc.sms

import android.content.Context
import android.provider.Telephony
import android.telephony.SmsManager

object SmsRepository {

    private const val INBOX_LIMIT = 200

    /** Читает входящие SMS и возвращает готовый JSON-массив. */
    fun readInboxJson(context: Context): String {
        val out = StringBuilder("[")
        var first = true
        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                ),
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                var count = 0
                while (cursor.moveToNext() && count < INBOX_LIMIT) {
                    val id = cursor.getString(0) ?: ""
                    val address = cursor.getString(1) ?: ""
                    val body = cursor.getString(2) ?: ""
                    val date = cursor.getLong(3)
                    if (!first) out.append(',')
                    first = false
                    out.append("{\"id\":\"").append(id.jsonEscape())
                        .append("\",\"address\":\"").append(address.jsonEscape())
                        .append("\",\"date\":").append(date)
                        .append(",\"body\":\"").append(body.jsonEscape())
                        .append("\"}")
                    count++
                }
            }
        } catch (_: Exception) {
            return "[]"
        }
        return out.append(']').toString()
    }

    /** Удаляет SMS с устройства. Возвращает true если удалено хотя бы одно сообщение. */
    fun delete(context: Context, msgId: String?, from: String, text: String): Boolean {
        return try {
            val resolver = context.contentResolver
            val rows = if (!msgId.isNullOrEmpty()) {
                resolver.delete(
                    Telephony.Sms.CONTENT_URI,
                    "${Telephony.Sms._ID} = ?",
                    arrayOf(msgId),
                )
            } else {
                resolver.delete(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.BODY} = ?",
                    arrayOf(from, text),
                )
            }
            rows > 0
        } catch (_: Exception) {
            false
        }
    }

    /** Отправляет SMS (multipart для длинных текстов). Возвращает пару ok/error. */
    fun send(context: Context, to: String, text: String): Pair<Boolean, String> {
        if (to.isBlank() || text.isBlank()) return false to "пустой номер или текст"
        return try {
            val sm = context.getSystemService(SmsManager::class.java)
                ?: return false to "SmsManager недоступен"
            val parts = sm.divideMessage(text)
            if (parts.size <= 1) {
                sm.sendTextMessage(to, null, text, null, null)
            } else {
                sm.sendMultipartTextMessage(to, null, parts, null, null)
            }
            true to ""
        } catch (e: Exception) {
            false to (e.message ?: e.javaClass.simpleName)
        }
    }

    fun String.jsonEscape(): String = buildString(length) {
        for (c in this@jsonEscape) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }
}
