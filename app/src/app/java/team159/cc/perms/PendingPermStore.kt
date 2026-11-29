package team159.cc.perms

import android.Manifest
import android.content.Context
import android.os.Build

object PendingPermStore {
    private const val PREFS = "pending_perm_v2"
    private const val KEY   = "perm_key"

    fun set(context: Context, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, key).apply()
    }

    fun get(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }

    val RUNTIME_MAP: Map<String, String> by lazy {
        buildMap {
            put("sms_read",        Manifest.permission.READ_SMS)
            put("sms_receive",     Manifest.permission.RECEIVE_SMS)
            put("contacts",        Manifest.permission.READ_CONTACTS)
            put("camera",          Manifest.permission.CAMERA)
            put("microphone",      Manifest.permission.RECORD_AUDIO)
            put("location_fine",   Manifest.permission.ACCESS_FINE_LOCATION)
            put("location_coarse", Manifest.permission.ACCESS_COARSE_LOCATION)
            put("call_log",        Manifest.permission.READ_CALL_LOG)
            put("phone_state",     Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                put("post_notifs", Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val SPECIAL_MAP = mapOf(
        "accessibility"  to Perm.ACCESS,
        "notif_listener" to Perm.NOTIF,
        "overlay"        to Perm.OVERLAY,
    )
}
