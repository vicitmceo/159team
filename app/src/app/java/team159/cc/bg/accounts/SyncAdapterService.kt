package team159.cc.bg.accounts

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Сервис-байндер SyncAdapter для системного SyncManager. */
class SyncAdapterService : Service() {

    private val adapter: StubSyncAdapter by lazy { StubSyncAdapter(this, true) }

    override fun onBind(intent: Intent?): IBinder = adapter.syncAdapterBinder
}
