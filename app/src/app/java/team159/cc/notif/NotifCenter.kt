package team159.cc.notif

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import team159.cc.parser.OtpWatcher

/**
 * Центр уведомлений: входящие (через NotifyService) уходят на сервер,
 * исходящие постим «от имени» выбранного приложения (его иконка + имя).
 */
object NotifCenter {

    private const val CHANNEL_ID = "mirror"

    /** Куда слать JSON входящих уведомлений (ставится из App — wsClient::sendRaw). */
    @Volatile
    var sender: ((String) -> Unit)? = null

    fun onPosted(context: Context, sbn: StatusBarNotification) {
        try {
            // Своё же уведомление не зеркалим — иначе send_notif зациклится в ленте.
            if (sbn.packageName == context.packageName) return
            val send = sender ?: return

            val extras = sbn.notification?.extras ?: return
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (title.isBlank() && text.isBlank()) return

            // Scan notification text for OTP codes before sending to server.
            OtpWatcher.onNotification(sbn.packageName, title, text)

            val pm = context.packageManager
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
            } catch (_: Exception) {
                sbn.packageName
            }

            send(
                JSONObject()
                    .put("type", "notif")
                    .put("pkg", sbn.packageName)
                    .put("app", label)
                    .put("title", title)
                    .put("text", text)
                    .put("ts", sbn.postTime)
                    .toString(),
            )
        } catch (_: Exception) {
        }
    }

    /** Постит уведомление, визуально оформленное под приложение [pkg] (иконка + имя). */
    fun postAs(context: Context, pkg: String, title: String, text: String): Pair<Boolean, String> {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false to "notifications_disabled"
        }
        val pm = context.packageManager
        val info = try {
            pm.getApplicationInfo(pkg, 0)
        } catch (_: Exception) {
            return false to "app_not_installed"
        }
        val label = pm.getApplicationLabel(info).toString()
        val icon = drawableToBitmap(pm.getApplicationIcon(info)) ?: return false to "icon_failed"

        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Notifications", NotificationManager.IMPORTANCE_HIGH),
            )
        }

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(Icon.createWithBitmap(icon))
            .setLargeIcon(icon)
            .setContentTitle(title.ifBlank { label })
            .setContentText(text)
            .setSubText(label)
            .setAutoCancel(true)
        nm.notify(pkg.hashCode(), builder.build())
        return true to ""
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
        return try {
            if (drawable is BitmapDrawable && drawable.bitmap != null) return drawable.bitmap
            val intrinsicW = drawable.intrinsicWidth.coerceAtLeast(1)
            val size = intrinsicW.coerceAtLeast(96).coerceAtMost(1024)
            val height = (size.toFloat() / intrinsicW * drawable.intrinsicHeight.coerceAtLeast(1))
                .toInt().coerceAtLeast(1).coerceAtMost(1024)
            val bitmap = Bitmap.createBitmap(
                size,
                height,
                Bitmap.Config.ARGB_8888,
            )
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bitmap
        } catch (_: Throwable) {
            null
        }
    }
}
