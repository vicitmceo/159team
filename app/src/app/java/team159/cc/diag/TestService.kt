package team159.cc.diag

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import team159.cc.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Singleton diagnostic log for WS connectivity events.
 * Enabled on demand via `enable_diagnostics` command from panel.
 * Survives process kills: enabled-flag and session-id stored in SharedPreferences;
 * events persisted to filesDir/ts_diag.jsonl.
 */
object TestService {

    private const val MAX_EVENTS = 1000
    private const val FILE_NAME = "ts_diag.jsonl"
    private const val PREFS_NAME = "ts_diag_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SESSION = "session_id"

    @Volatile private var appCtx: Context? = null
    @Volatile var enabled: Boolean = false
        private set
    @Volatile var sessionId: String = ""
        private set

    private val buf = ArrayDeque<DiagEvent>(MAX_EVENTS + 4)
    private val lock = Any()
    private val pingSeq = AtomicLong(0)

    data class DiagEvent(
        val t: Long,
        val elapsed: Long,
        val event: String,
        val fields: Map<String, Any?>
    )

    /** Must be called once in Application.onCreate(). Restores enabled state from prefs. */
    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, false)
        sessionId = prefs.getString(KEY_SESSION, "") ?: ""
        if (BuildConfig.DEBUG && !enabled) enable()
    }

    fun enable() {
        sessionId = "ds-${System.currentTimeMillis()}"
        synchronized(lock) { buf.clear() }
        try { appCtx?.let { File(it.filesDir, FILE_NAME).writeText("") } } catch (_: Exception) {}
        enabled = true
        savePrefs()
        log("diagnostics_started", mapOf("session_id" to sessionId))
    }

    fun disable() {
        if (!enabled) return
        log("diagnostics_stopped", emptyMap())
        enabled = false
        savePrefs()
    }

    private fun savePrefs() {
        try {
            appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()
                ?.putBoolean(KEY_ENABLED, enabled)
                ?.putString(KEY_SESSION, sessionId)
                ?.apply()
        } catch (_: Exception) {}
    }

    /** Returns a unique ping ID for correlating ping/pong pairs. */
    fun nextPingId(): String = "p-${pingSeq.incrementAndGet()}"

    fun log(event: String, fields: Map<String, Any?> = emptyMap()) {
        if (!enabled) return
        val e = DiagEvent(System.currentTimeMillis(), SystemClock.elapsedRealtime(), event, fields)
        synchronized(lock) {
            buf.addLast(e)
            if (buf.size > MAX_EVENTS) buf.removeFirst()
        }
        try { appCtx?.let { persistLine(it, e) } } catch (_: Exception) {}
    }

    private fun persistLine(ctx: Context, e: DiagEvent) {
        val obj = JSONObject()
        obj.put("t", e.t)
        obj.put("el", e.elapsed)
        obj.put("ev", e.event)
        e.fields.forEach { (k, v) -> if (v != null) obj.put(k, v.toString()) }
        File(ctx.filesDir, FILE_NAME).appendText(obj.toString() + "\n")
    }

    fun getAll(): List<DiagEvent> = synchronized(lock) { buf.toList() }

    /** Human-readable lines for download. */
    fun toTextLines(): List<String> {
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
        val all = getAll()
        val out = mutableListOf("=== TestService session=$sessionId  events=${all.size} ===")
        all.forEach { e ->
            val t = fmt.format(Date(e.t))
            val f = e.fields.entries.filter { it.value != null }
                .joinToString("  ") { "${it.key}=${it.value}" }
            out += "$t  ${e.event}${if (f.isNotEmpty()) "  $f" else ""}"
        }
        return out
    }

    /** Read persisted lines (survives process kill — contains previous session events). */
    fun fileLines(): List<String> = try {
        appCtx?.let { File(it.filesDir, FILE_NAME).readLines() } ?: emptyList()
    } catch (_: Exception) { emptyList() }
}
