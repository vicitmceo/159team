package team159.cc.bg

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

/**
 * Sticky-заглушка под будущий guided-overlay (подсказки поверх чужих экранов).
 * Каркас совпадает с OverlayService: START_STICKY, без foreground-уведомления.
 */
class GuidedOverlayService : Service() {

    companion object {
        fun start(context: Context) {
            try {
                context.startService(Intent(context, GuidedOverlayService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null
}
