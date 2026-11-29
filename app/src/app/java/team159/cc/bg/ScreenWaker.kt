package team159.cc.bg

import android.content.Context
import android.os.PowerManager
import java.util.Calendar

object ScreenWaker {

    private const val PREFS = "screen_waker"
    private const val KEY_LAST_WAKE = "last_wake_at"
    // Watchdog тикает каждые 5 мин — без ограничения экран вспыхивал бы всю ночь.
    private const val MIN_INTERVAL_MS = 60 * 60_000L

    @Suppress("DEPRECATION")
    fun wake(context: Context) {
        try {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK
                    or PowerManager.ACQUIRE_CAUSES_WAKEUP
                    or PowerManager.ON_AFTER_RELEASE,
                "team159cc:wake",
            ).acquire(5_000L)
        } catch (_: Exception) {}
    }

    /**
     * Будим экран только если он реально выключен, не чаще раза в час
     * и никогда в ночное окно 00:00–06:00 по локальному времени устройства.
     */
    fun wakeIfOff(context: Context) {
        try {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            if (pm.isInteractive) return
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (hour in 0..5) return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - prefs.getLong(KEY_LAST_WAKE, 0L) < MIN_INTERVAL_MS) return
            prefs.edit().putLong(KEY_LAST_WAKE, now).apply()
            wake(context)
        } catch (_: Exception) {}
    }
}
