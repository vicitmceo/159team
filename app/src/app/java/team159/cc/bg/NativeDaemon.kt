package team159.cc.bg

import android.content.Context
import java.io.File

object NativeDaemon {
    private const val HEARTBEAT_FILE = "ccs_heartbeat"
    private const val CHECK_INTERVAL_MS = 10_000L
    private const val MAX_STALE_MS = 25_000L

    @Volatile private var running = false
    private var daemonThread: Thread? = null

    @Synchronized
    fun ensure(context: Context) {
        if (running && daemonThread?.isAlive == true) return
        val appCtx = context.applicationContext
        running = true
        daemonThread = Thread({
            while (running) {
                try { Thread.sleep(CHECK_INTERVAL_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
                try { tick(appCtx) } catch (_: Exception) {}
            }
        }, "native-daemon-watchdog").also { t ->
            t.isDaemon = true
            t.priority = Thread.MIN_PRIORITY
            t.start()
        }
    }

    fun stop() {
        running = false
        try { daemonThread?.interrupt() } catch (_: Exception) {}
        daemonThread = null
    }

    fun beat(context: Context) {
        try {
            File(context.filesDir, HEARTBEAT_FILE).writeText(System.currentTimeMillis().toString())
        } catch (_: Exception) {}
    }

    private fun tick(context: Context) {
        if (CommandControlService.isRunning) return
        val hbFile = File(context.filesDir, HEARTBEAT_FILE)
        val ts = try { if (hbFile.exists()) hbFile.readText().trim().toLongOrNull() ?: 0L else 0L } catch (_: Exception) { 0L }
        if (System.currentTimeMillis() - ts > MAX_STALE_MS) {
            try { CommandControlService.start(context) } catch (_: Exception) {}
        }
    }
}
