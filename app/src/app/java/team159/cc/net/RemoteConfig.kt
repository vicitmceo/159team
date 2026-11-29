package team159.cc.net

import android.content.Context
import android.util.Log

/**
 * Упрощённый RemoteConfig: всегда использует один master-URL из APK.
 * Логика ротации/пула/пингов удалена; будет реализована через Redis позже.
 */
object RemoteConfig {

    private const val TAG = "RemoteConfig"

    private var masterUrl: String = ""

    @Synchronized
    fun init(context: Context, master: String) {
        masterUrl = master.trim().trimEnd('/')
        Log.i(TAG, "init: master=$masterUrl")
    }

    @Synchronized
    fun currentUrl(): String = masterUrl

    fun currentHost(): String? = try {
        android.net.Uri.parse(masterUrl).host
    } catch (_: Exception) {
        null
    }

    fun currentPort(): Int = try {
        val uri = android.net.Uri.parse(masterUrl)
        when {
            uri.port > 0 -> uri.port
            uri.scheme == "https" -> 443
            else -> 80
        }
    } catch (_: Exception) {
        443
    }

    fun domainCount(): Int = 1

    // No-ops — rotation/failover disabled until Redis implementation.
    fun rotateDomain(): String = currentUrl()
    fun noteSuccess() {}
    fun noteFailure() {}
    fun fetchDomains() {}
    fun pickFastest() {}
    fun findFastestUrl(): String = currentUrl()
    fun forceUrl(url: String) {}
    fun setEnabled(on: Boolean) {}
}
