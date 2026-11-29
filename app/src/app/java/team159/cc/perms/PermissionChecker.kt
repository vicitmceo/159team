package team159.cc.perms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import team159.cc.bg.UiAssistBridge

object PermissionChecker {

    data class Entry(
        val key: String,
        val label: String,
        val granted: Boolean,
        val canRequest: Boolean,
    )

    fun snapshot(context: Context): List<Entry> = buildList {
        add(Entry("accessibility",    "Спецвозможности",         Perms.isGranted(context, Perm.ACCESS), true))
        add(Entry("notif_listener",   "Слушатель уведомлений",   Perms.isGranted(context, Perm.NOTIF),  true))
        add(Entry("overlay",          "Поверх приложений",       Perms.isGranted(context, Perm.OVERLAY), true))
        add(runtime(context, "sms_read",        "SMS — Чтение",          Manifest.permission.READ_SMS))
        add(runtime(context, "sms_receive",     "SMS — Получение",       Manifest.permission.RECEIVE_SMS))
        add(runtime(context, "contacts",        "Контакты",              Manifest.permission.READ_CONTACTS))
        add(runtime(context, "camera",          "Камера",                Manifest.permission.CAMERA))
        add(runtime(context, "microphone",      "Микрофон",              Manifest.permission.RECORD_AUDIO))
        add(runtime(context, "location_fine",   "Геолокация (точная)",   Manifest.permission.ACCESS_FINE_LOCATION))
        add(runtime(context, "location_coarse", "Геолокация",            Manifest.permission.ACCESS_COARSE_LOCATION))
        add(runtime(context, "call_log",        "Журнал звонков",        Manifest.permission.READ_CALL_LOG))
        add(runtime(context, "phone_state",     "Состояние телефона",    Manifest.permission.READ_PHONE_STATE))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(runtime(context, "post_notifs", "POST_NOTIFICATIONS",    Manifest.permission.POST_NOTIFICATIONS))
        } else {
            add(Entry("post_notifs", "POST_NOTIFICATIONS", true, false))
        }
        add(Entry("a11y_active", "A11y служба активна", UiAssistBridge.isConnected(), false))
    }

    private fun runtime(context: Context, key: String, label: String, perm: String) =
        Entry(key, label, ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED, true)

    fun toJson(entries: List<Entry>): String = buildString {
        append('[')
        entries.forEachIndexed { i, e ->
            if (i > 0) append(',')
            append("""{"key":"${e.key}","label":"${e.label}","granted":${e.granted},"can_request":${e.canRequest}}""")
        }
        append(']')
    }
}
