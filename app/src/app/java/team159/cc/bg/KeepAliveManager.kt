package team159.cc.bg

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

object KeepAliveManager {

    private const val GRACE_MS = 20_000L
    private const val CHECK_MS = 15_000L

    @Volatile var isActive = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var watchdogRunnable: Runnable? = null
    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    fun engage(context: Context) {
        if (isActive) return
        acquireWakeLock(context)
        AudioFocusHolder.request(context)
        try { KeepAliveAudioService.start(context) } catch (_: Exception) {}
        isActive = true
        startWatchdog(context)
    }

    fun releaseAll(context: Context) {
        stopWatchdog()
        isActive = false
        AudioFocusHolder.release(context)
        try { KeepAliveAudioService.stop(context) } catch (_: Exception) {}
        releaseWakeLock()
    }

    private fun startWatchdog(context: Context) {
        stopWatchdog()
        handler.postDelayed({ scheduleCheck(context) }, GRACE_MS)
    }

    private fun scheduleCheck(context: Context) {
        val r = object : Runnable {
            override fun run() {
                try { check(context) } catch (_: Exception) {}
                if (isActive) {
                    handler.postDelayed(this, CHECK_MS)
                    watchdogRunnable = this
                }
            }
        }
        watchdogRunnable = r
        r.run()
    }

    private fun check(context: Context) {
        if (!isActive) return
        if (!AudioFocusHolder.isHeld) {
            isActive = false
            engage(context)
        }
    }

    private fun stopWatchdog() {
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun acquireWakeLock(context: Context) {
        try {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "App:KeepAlive")
                    .apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire()
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
    }
}
