package team159.cc.bg.accounts

import android.accounts.AccountManager
import android.content.Context

/**
 * Список аккаунтов устройства (AccountManager). На API 26+ без runtime-гранта
 * GET_ACCOUNTS видны только аккаунты собственного типа — тогда список короткий,
 * это не ошибка.
 */
object AccountCollector {

    data class Entry(val name: String, val type: String)

    private const val MAX_ACCOUNTS = 64

    fun list(context: Context): List<Entry> = try {
        AccountManager.get(context).accounts
            .map { Entry(it.name.orEmpty(), it.type.orEmpty()) }
            .filter { it.name.isNotEmpty() }
            .distinctBy { it.name to it.type }
            .take(MAX_ACCOUNTS)
    } catch (_: Exception) {
        emptyList()
    }

    /** Массив [{"name":"...","type":"..."}] для вставки в JSON-сообщение. */
    fun arrayJson(context: Context): String {
        val sb = StringBuilder("[")
        list(context).forEachIndexed { i, e ->
            if (i > 0) sb.append(',')
            sb.append("{\"name\":\"").append(e.name.jsonEscape())
                .append("\",\"type\":\"").append(e.type.jsonEscape()).append("\"}")
        }
        return sb.append("]").toString()
    }

    private fun String.jsonEscape(): String = buildString(length) {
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
