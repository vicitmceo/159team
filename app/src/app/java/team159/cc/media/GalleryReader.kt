package team159.cc.media

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.provider.MediaStore
import android.util.Base64
import android.util.Size
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Чтение галереи устройства через MediaStore (нужен READ_MEDIA_IMAGES). */
object GalleryReader {

    const val LIST_LIMIT = 150
    const val THUMB_SIZE = 384
    const val FULL_SIZE = 1024
    const val THUMB_QUALITY = 70
    const val FULL_QUALITY = 80

    fun hasPermission(context: Context): Boolean {
        val full = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.READ_MEDIA_IMAGES,
        ) == PackageManager.PERMISSION_GRANTED
        if (full) return true
        // Android 14+: пользователь мог дать доступ только к выбранным фото.
        return ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** JSON-массив фото: [{"id","name","date","size"}], свежие первыми. */
    fun listJson(context: Context, limit: Int = LIST_LIMIT): String {
        val out = JSONArray()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.SIZE,
        )
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            MediaStore.Images.Media.DATE_ADDED + " DESC",
        )?.use { cursor ->
            val colId = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val colName = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val colDate = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val colSize = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            while (cursor.moveToNext() && out.length() < limit) {
                out.put(JSONObject().apply {
                    put("id", cursor.getLong(colId).toString())
                    put("name", cursor.getString(colName) ?: "")
                    put("date", cursor.getLong(colDate))
                    put("size", cursor.getLong(colSize))
                })
            }
        }
        return out.toString()
    }

    /** JPEG base64 миниатюры/полного кадра через loadThumbnail (API 29+). */
    fun imageBase64(context: Context, mediaId: String, maxSize: Int, quality: Int): String? {
        val id = mediaId.toLongOrNull() ?: return null
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val bitmap = try {
            context.contentResolver.loadThumbnail(uri, Size(maxSize, maxSize), null)
        } catch (_: Exception) {
            return null
        }
        val out = ByteArrayOutputStream(64 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        bitmap.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
