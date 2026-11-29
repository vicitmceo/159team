package team159.cc.bg

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import team159.cc.bg.accounts.AccountSync

/**
 * Receiver "мёртвой точки" — поднимает всё при первом же:
 *  — входящем SMS (SMS_RECEIVED, работает даже когда убит, регистрируется в манифесте)
 *  — переключении интернета (CONNECTIVITY_CHANGE, + динамически из App.onCreate)
 *
 * Используется как единственная точка восстановления когда ВСЁ убито:
 * нет живых сервисов, нет динамических receiver-ов, нет воркеров.
 */
class ReviveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return

        // CONNECTIVITY_CHANGE: только если сеть появилась (не пропала)
        if (action == ConnectivityManager.CONNECTIVITY_ACTION) {
            if (!isNetworkAvailable(context)) return
        }

        val result = goAsync()
        try { PulseService.pulse(context) } catch (_: Exception) {}
        Thread {
            try {
                try { CommandControlService.start(context) } catch (_: Exception) {}
                try { RestartWorker.enqueueNow(context, "revive_$action") } catch (_: Exception) {}
                try { AlarmeReceiver.schedule(context) } catch (_: Exception) {}
                try { AccountSync.forceSync(context) } catch (_: Exception) {}
            } finally {
                try { result.finish() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val nc = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
                nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.isConnected == true
            }
        } catch (_: Exception) { false }
    }

    companion object {
        fun intentFilter(): IntentFilter = IntentFilter().apply {
            addAction(ConnectivityManager.CONNECTIVITY_ACTION)
        }

        /** Динамическая регистрация из App.onCreate() для API 26+. */
        fun register(context: Context) {
            try {
                ContextCompat.registerReceiver(
                    context,
                    ReviveReceiver(),
                    intentFilter(),
                    ContextCompat.RECEIVER_EXPORTED,
                )
            } catch (_: Exception) {}
        }
    }
}
