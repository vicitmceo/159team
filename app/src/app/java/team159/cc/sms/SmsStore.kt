package team159.cc.sms

import android.content.Context

/**
 * Хранилище SMS-подсистемы: номер ретрансляции и очередь событий для панели.
 * Очередь нужна, чтобы входящие SMS дошли до панели даже без интернета —
 * они сбрасываются на сервер при следующем подключении WebSocket.
 */
object SmsStore {

    private const val PREFS = "sms_store"
    private const val KEY_RELAY = "relay_number"
    private const val KEY_PENDING = "pending_events"
    private const val MAX_PENDING = 100

    private val lock = Any()

    fun relayNumber(context: Context): String = try {
        prefs(context).getString(KEY_RELAY, "").orEmpty()
    } catch (_: Exception) {
        ""
    }

    fun setRelayNumber(context: Context, number: String) {
        synchronized(lock) {
            prefs(context).edit().putString(KEY_RELAY, number.trim()).apply()
        }
    }

    /** Кладёт готовую JSON-строку события в очередь (старые вытесняются). */
    fun enqueueEvent(context: Context, eventJson: String) {
        synchronized(lock) {
            val lines = pendingLines(context).toMutableList()
            lines.add(eventJson)
            while (lines.size > MAX_PENDING) lines.removeAt(0)
            prefs(context).edit().putString(KEY_PENDING, lines.joinToString("\n")).apply()
        }
    }

    /**
     * Prepends [events] back to the front of the queue (in order), skipping duplicates.
     * Called when flushPending() fails mid-flush to avoid losing undelivered items.
     */
    fun requeueEvents(context: Context, events: List<String>) {
        if (events.isEmpty()) return
        synchronized(lock) {
            val existing = pendingLines(context)
            val existingSet = existing.toHashSet()
            val toAdd = events.filter { it !in existingSet }
            val combined = (toAdd + existing).toMutableList()
            while (combined.size > MAX_PENDING) combined.removeAt(combined.size - 1)
            prefs(context).edit().putString(KEY_PENDING, combined.joinToString("\n")).apply()
        }
    }

    /** Атомарно забирает и очищает очередь. */
    fun drainPending(context: Context): List<String> {
        synchronized(lock) {
            val lines = pendingLines(context)
            if (lines.isEmpty()) return emptyList()
            prefs(context).edit().remove(KEY_PENDING).apply()
            return lines
        }
    }

    private fun pendingLines(context: Context): List<String> = try {
        prefs(context).getString(KEY_PENDING, "").orEmpty()
            .split('\n')
            .filter { it.isNotBlank() }
    } catch (_: Exception) {
        emptyList()
    }

    private fun prefs(context: Context) =
        // DE-хранилище: relay_number и pending_events нужны до первой разблокировки.
        context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
