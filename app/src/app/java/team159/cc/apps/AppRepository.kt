package team159.cc.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.util.Base64
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

object AppRepository {

    data class AppInfo(val pkg: String, val label: String, val iconB64: String)

    fun list(context: Context): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        @Suppress("DEPRECATION")
        val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            pm.queryIntentActivities(intent, 0)
        }
        return infos
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
            .take(200)
            .map { ri ->
                val pkg = ri.activityInfo.packageName
                val label = ri.loadLabel(pm).toString()
                val b64 = try {
                    drawableToJpegB64(ri.loadIcon(pm))
                } catch (_: Exception) { "" }
                AppInfo(pkg, label, b64)
            }
    }

    fun toJson(apps: List<AppInfo>): JSONArray {
        val arr = JSONArray()
        for (a in apps) {
            arr.put(JSONObject().apply {
                put("pkg", a.pkg)
                put("label", a.label)
                put("icon", a.iconB64)
            })
        }
        return arr
    }

    private fun drawableToJpegB64(d: android.graphics.drawable.Drawable): String {
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, 32, 32)
        d.draw(canvas)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
