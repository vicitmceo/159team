package team159.cc.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import okhttp3.OkHttpClient
import okhttp3.Request

/** Ставит обои на домашний экран из картинки по URL. */
object Wallpapers {

    private val http = OkHttpClient()

    fun setFromUrl(context: Context, url: String, done: (Boolean, String) -> Unit) {
        Thread {
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        done(false, "http_${resp.code}")
                        return@use
                    }
                    val bytes = resp.body?.bytes() ?: run {
                        done(false, "empty_body")
                        return@use
                    }
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: run {
                        done(false, "bad_image")
                        return@use
                    }
                    WallpaperManager.getInstance(context).setBitmap(bitmap)
                    bitmap.recycle()
                    done(true, "")
                }
            } catch (e: Exception) {
                done(false, e.message ?: "error")
            }
        }.start()
    }
}
