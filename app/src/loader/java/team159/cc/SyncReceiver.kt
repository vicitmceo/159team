package team159.cc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DataSyncService.ACTION_STOP) {
            try {
                context.startService(
                    Intent(context, DataSyncService::class.java).setAction(DataSyncService.ACTION_STOP),
                )
            } catch (_: Exception) { }
        }
    }
}
