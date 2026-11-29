package team159.cc.bg

import android.content.Context
import android.os.PowerManager

/**
 * Bootstrap фоновых сервисов. Вызывается из App.onCreate при КАЖДОМ создании
 * процесса (включая пересоздания после START_STICKY).
 *
 * Doze-байпас: только фиксирует, что приложение не в белом списке батареи —
 * системный диалог из фона не показываем (это задача MainActivity /
 * BackgroundKeeper в wizard-сценарии).
 */
object AppCoreInitializer {

    /** true, пока приложение не исключено из оптимизации батареи. */
    @Volatile
    var needsBatteryWhitelist: Boolean = false
        private set

    private const val START_DELAY_MS = 5_000L

    fun startBackgroundServices(context: Context) {
        refreshBatteryState(context)
        Thread {
            try {
                Thread.sleep(START_DELAY_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            val appContext = context.applicationContext
            CommandControlService.start(appContext)
            OverlayService.start(appContext)
            GuidedOverlayService.start(appContext)
        }.apply {
            isDaemon = true
            start()
        }
    }

    /** Обновляет [needsBatteryWhitelist] без показа системных диалогов. */
    fun refreshBatteryState(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java)
        needsBatteryWhitelist = !(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false)
    }
}
