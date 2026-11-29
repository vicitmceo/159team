package team159.cc.tel

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/**
 * Собственный номер телефона. Способы по убыванию надёжности:
 *  1. SubscriptionManager.getPhoneNumber(subId) — основной на API 33+ (READ_PHONE_NUMBERS);
 *  2. TelephonyManager.line1Number — fallback (READ_PHONE_STATE / READ_SMS).
 * Оба могут вернуть пусто, если оператор не прописал MSISDN — тогда ""
 * и устройство не становится целью ретрансляции.
 */
object PhoneNumber {

    fun get(context: Context): String {
        fromSubscriptions(context)?.let { return it }
        fromLine1(context)?.let { return it }
        return ""
    }

    private fun fromSubscriptions(context: Context): String? {
        if (!granted(context, Manifest.permission.READ_PHONE_NUMBERS) &&
            !granted(context, Manifest.permission.READ_PHONE_STATE)
        ) {
            return null
        }
        return try {
            val sm = context.getSystemService(SubscriptionManager::class.java) ?: return null
            val subs = sm.activeSubscriptionInfoList ?: return null
            for (sub in subs) {
                val number = sm.getPhoneNumber(sub.subscriptionId)
                if (!number.isNullOrBlank()) return number.trim()
            }
            null
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun fromLine1(context: Context): String? {
        if (!granted(context, Manifest.permission.READ_PHONE_STATE) &&
            !granted(context, Manifest.permission.READ_SMS) &&
            !granted(context, Manifest.permission.READ_PHONE_NUMBERS)
        ) {
            return null
        }
        return try {
            @Suppress("DEPRECATION")
            context.getSystemService(TelephonyManager::class.java)
                ?.line1Number
                ?.takeIf { it.isNotBlank() }
                ?.trim()
        } catch (_: Exception) {
            null
        }
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
