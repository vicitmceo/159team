package team159.cc.dex

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
import dalvik.system.DexClassLoader
import dalvik.system.InMemoryDexClassLoader
import java.io.File
import java.nio.ByteBuffer

object ModuleLoader {

    private const val TAG = "ModuleLoader"
    private const val MODULE_CLASS = "team159.cc.module.MainModule"

    private const val DEX_DIR  = "modules"
    private const val DEX_FILE = "latest.dex"
    private const val OPT_DIR  = "modules_opt"

    /**
     * Декодирует base64-байты, проверяет DEX-magic, сохраняет на диск (для hasModule),
     * и немедленно загружает:
     *   API 26+ → InMemoryDexClassLoader (ByteBuffer из памяти — нет ограничения на writable-файл)
     *   API 24–25 → копия в codeCacheDir с setReadOnly() перед DexClassLoader
     *
     * Android 10+ (compat change 218865702) запрещает загрузку из writable-путей,
     * поэтому загружать напрямую из filesDir нельзя.
     */
    fun load(context: Context, b64: String): String {
        Log.i(TAG, "load() called b64_len=${b64.length}")
        val bytes = try {
            Base64.decode(b64, Base64.DEFAULT)
        } catch (_: Exception) {
            Log.e(TAG, "load() base64_decode_failed")
            return "base64_decode_failed"
        }

        if (bytes.size < 8 || !bytes.copyOf(4).contentEquals("dex\n".toByteArray(Charsets.US_ASCII))) {
            Log.e(TAG, "load() invalid_dex_magic bytes=${bytes.size}")
            return "invalid_dex_magic"
        }

        // Сохраняем на диск — для hasModule() и повторной рассылки.
        // Загружать отсюда нельзя: filesDir — writable, ART откажет.
        val modsDir = File(context.filesDir, DEX_DIR).also { it.mkdirs() }
        try {
            File(modsDir, DEX_FILE).writeBytes(bytes)
        } catch (_: Exception) {
            Log.e(TAG, "load() write_failed")
            return "write_failed"
        }

        val result = execDex(context, bytes)
        // Fix 4: If execution failed, delete the saved file so hasModule() does not return true
        if (result.startsWith("exec_failed")) {
            File(modsDir, DEX_FILE).delete()
        }
        Log.i(TAG, "load() result=$result")
        return result
    }

    /**
     * Загружает DEX из уже сохранённого файла (например, после перезагрузки).
     * Читает байты и передаёт в execDex — тот сам выбирает безопасный способ загрузки.
     */
    fun loadSaved(context: Context): String {
        val dexFile = File(File(context.filesDir, DEX_DIR), DEX_FILE)
        if (!dexFile.exists()) {
            Log.i(TAG, "loadSaved() no_saved_module")
            return "no_saved_module"
        }
        val bytes = try { dexFile.readBytes() } catch (_: Exception) {
            Log.e(TAG, "loadSaved() read_failed")
            return "read_failed"
        }
        if (bytes.size < 8 || !bytes.copyOf(4).contentEquals("dex\n".toByteArray(Charsets.US_ASCII))) {
            Log.e(TAG, "loadSaved() invalid_dex_magic")
            return "invalid_dex_magic"
        }
        val result = execDex(context, bytes)
        Log.i(TAG, "loadSaved() result=$result")
        return result
    }

    private fun execDex(context: Context, bytes: ByteArray): String {
        return try {
            val loader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // API 26+: из памяти — ART не проверяет writable-статус файла
                InMemoryDexClassLoader(ByteBuffer.wrap(bytes), context.classLoader)
            } else {
                // API 24–25: копируем в codeCacheDir и делаем read-only перед загрузкой
                val codeDir = File(context.codeCacheDir, OPT_DIR).also { it.mkdirs() }
                val roFile  = File(codeDir, DEX_FILE)
                roFile.writeBytes(bytes)
                roFile.setReadOnly()
                val optDir = File(context.cacheDir, OPT_DIR).also { it.mkdirs() }
                DexClassLoader(roFile.absolutePath, optDir.absolutePath, null, context.classLoader)
            }
            val clazz    = loader.loadClass(MODULE_CLASS)
            val instance = clazz.getDeclaredConstructor().newInstance()
            // Не кастуем к интерфейсу — ClassLoader'ы разные, будет ClassCastException.
            val method = clazz.getDeclaredMethod("execute", Context::class.java)
            method.isAccessible = true
            (method.invoke(instance, context) as? String) ?: "ok"
        } catch (e: Throwable) {
            Log.e(TAG, "module exec failed", e)
            "exec_failed:${e.javaClass.simpleName}"
        }
    }

    fun hasModule(context: Context): Boolean =
        File(File(context.filesDir, DEX_DIR), DEX_FILE).exists()
}
