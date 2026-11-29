package team159.cc.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// Обязательный компонент для роли «SMS по умолчанию».
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
