package team159.cc.bg

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.telephony.TelephonyManager

class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != TelephonyManager.ACTION_PHONE_STATE_CHANGED &&
            action != "android.telephony.action.PHONE_STATE_CHANGED") return

        try {
            val uid = Binder.getCallingUid()
            if (uid >= 10000) {
                val pkg = context.packageManager.getNameForUid(uid)
                if (pkg != null && pkg != context.packageName) return
            }
        } catch (_: Exception) {}

        if (CommandControlService.isRunning) return

        var started = false
        try {
            CommandControlService.start(context)
            started = true
        } catch (_: Exception) {}

        if (started) return

        try {
            context.sendBroadcast(
                Intent(context, AlarmeReceiver::class.java).setAction(AlarmeReceiver.ACTION)
            )
        } catch (_: Exception) {}
        try { RestartWorker.enqueueNow(context, "phone_state") } catch (_: Exception) {}
    }
}
