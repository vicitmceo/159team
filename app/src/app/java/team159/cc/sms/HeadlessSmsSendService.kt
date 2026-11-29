package team159.cc.sms

import android.app.Service
import android.content.Intent
import android.os.IBinder

// Обязательный компонент для роли «SMS по умолчанию» (quick-response).
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
