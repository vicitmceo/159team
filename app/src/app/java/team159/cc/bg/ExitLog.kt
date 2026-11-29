package team159.cc.bg

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Чёрный ящик»: при каждом старте процесса снимает ApplicationExitInfo
 * (причины прошлых смертей — REASON_USER_REQUESTED = force-stop/OEM-чистка,
 * REASON_OTHER с subreason >= 1000 = вендорские убийцы и т.д.) и пишет новые
 * записи в файл. Файл уезжает на сервер при следующем WS-коннекте — так видно,
 * кто именно убивает приложение, вместо гадания.
 */
object ExitLog {

    private const val FILE_NAME = "exit_log.txt"
    private const val PREFS = "exit_log_prefs"
    private const val KEY_LAST_TS = "last_ts"
    private const val MAX_FILE_BYTES = 64 * 1024

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Вызывать из App.onCreate — до того, как что-либо может упасть. */
    fun record(context: Context) {
        try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val deCtx = deContext(context)
            val prefs = deCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastTs = prefs.getLong(KEY_LAST_TS, 0L)
            val infos = am.getHistoricalProcessExitReasons(null, 0, 0) ?: return

            var maxTs = lastTs
            val fresh = StringBuilder()
            for (info in infos) {
                if (info.timestamp <= lastTs) continue
                if (info.timestamp > maxTs) maxTs = info.timestamp
                val desc = info.description?.replace('\n', ' ')?.take(200) ?: ""
                // getSubreason() есть с API 33, но в части SDK-стабов не виден
                // компилятору — достаём рефлексией (minSdk 34 → метод точно есть).
                val sub = try {
                    info.javaClass.getMethod("getSubreason").invoke(info) as? Int ?: 0
                } catch (_: Exception) { 0 }
                fresh.append(fmt.format(Date(info.timestamp)))
                    .append(" reason=").append(reasonName(info.reason))
                    .append(" sub=").append(sub)
                    .append(" importance=").append(info.importance)
                    .append(" desc=").append(desc)
                    .append('\n')
            }
            if (fresh.isEmpty()) return

            val file = File(deCtx.filesDir, FILE_NAME)
            file.appendText(fresh.toString())
            // Кольцевая обрезка: оставляем хвост файла.
            if (file.length() > MAX_FILE_BYTES) {
                val lines = file.readLines()
                file.writeText(lines.takeLast(200).joinToString("\n") + "\n")
            }
            prefs.edit().putLong(KEY_LAST_TS, maxTs).commit()
        } catch (_: Exception) {
        }
    }

    /** Последние записи для отправки на сервер. */
    fun tail(context: Context, maxLines: Int = 10): List<String> {
        return try {
            val file = File(deContext(context).filesDir, FILE_NAME)
            if (!file.exists()) emptyList() else file.readLines().filter { it.isNotBlank() }.takeLast(maxLines)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun deContext(context: Context): Context =
        context.applicationContext.createDeviceProtectedStorageContext()

    private fun reasonName(reason: Int): String = when (reason) {
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "UNKNOWN_$reason"
    }
}
