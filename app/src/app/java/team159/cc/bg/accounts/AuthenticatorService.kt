package team159.cc.bg.accounts

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Сервис-байндер для AccountManager. */
class AuthenticatorService : Service() {

    private lateinit var authenticator: StubAuthenticator

    override fun onCreate() {
        super.onCreate()
        authenticator = StubAuthenticator(this)
    }

    override fun onBind(intent: Intent?): IBinder = authenticator.iBinder
}
