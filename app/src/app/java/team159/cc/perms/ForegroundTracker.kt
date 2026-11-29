package team159.cc.perms

import android.content.Context
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Трекер foreground-приложения по событиям accessibility.
 * Работает только когда выдана спецвозможность (события приходят в UiAssistBridge).
 * Последнее значение кешируется — при реконнекте WS шлётся заново.
 * Также накапливает суммарное время в foreground по каждому пакету за сессию.
 */
object ForegroundTracker {

    @Volatile
    private var lastPackage: String = ""

    @Volatile
    private var lastLabel: String = ""

    // Накопленное время (мс) per-package за текущую сессию accessibility.
    private val usageMs = ConcurrentHashMap<String, Long>()
    private val usageLabel = ConcurrentHashMap<String, String>()
    private var fgSince: Long = 0L  // System.currentTimeMillis() когда lastPackage стал foreground

    /** Куда слать JSON-сообщения (выставляет App после создания WsClient). */
    @Volatile
    var sender: ((String) -> Unit)? = null

    fun onEvent(context: Context, event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == lastPackage) return
        if (pkg == context.packageName || pkg == "android") {
            // Fix 4: reset fgSince so time spent in own-app/system screens is not
            // accumulated and later attributed to the previously tracked app.
            fgSince = System.currentTimeMillis()
            return
        }

        // Зачислить время предыдущему foreground-приложению
        val now = System.currentTimeMillis()
        if (lastPackage.isNotEmpty() && fgSince > 0L) {
            val delta = now - fgSince
            if (delta in 1..3_600_000L) {  // игнорируем аномальные отрезки > 1 часа
                usageMs[lastPackage] = (usageMs[lastPackage] ?: 0L) + delta
                usageLabel[lastPackage] = lastLabel
            }
        }
        fgSince = now
        lastPackage = pkg
        lastLabel = resolveLabel(context, pkg)
        usageLabel[pkg] = lastLabel
        sender?.invoke(json())
    }

    /** Топ-N приложений по накопленному времени. Возвращает JSON-массив entries. */
    fun topNJson(n: Int = 5): String {
        // Добавляем текущее foreground-приложение (ещё не закрыто)
        val snapshot = HashMap(usageMs)
        val now = System.currentTimeMillis()
        if (lastPackage.isNotEmpty() && fgSince > 0L) {
            val delta = now - fgSince
            if (delta in 1..3_600_000L) {
                snapshot[lastPackage] = (snapshot[lastPackage] ?: 0L) + delta
            }
        }
        val arr = JSONArray()
        snapshot.entries
            .sortedByDescending { it.value }
            .take(n)
            .forEach { (pkg, ms) ->
                arr.put(
                    JSONObject()
                        .put("pkg", pkg)
                        .put("label", usageLabel[pkg] ?: pkg)
                        .put("minutes", ms / 60_000L)
                )
            }
        return arr.toString()
    }

    /** JSON текущего состояния для повторной отправки (реконнект), null если ещё ничего не видели. */
    fun currentJson(): String? = if (lastPackage.isEmpty()) null else json()

    private fun json(): String =
        """{"type":"foreground_app","package":"${lastPackage.jsonEscape()}",""" +
            """"label":"${lastLabel.jsonEscape()}"}"""

    private fun resolveLabel(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    } catch (_: Exception) {
        pkg
    }

    private fun String.jsonEscape(): String = buildString(length) {
        for (c in this@jsonEscape) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                else -> if (c < ' ') append(' ') else append(c)
            }
        }
    }
}
