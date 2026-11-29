package team159.cc.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Режим транспорта: Reality (VLESS+TLS-spoofing через нативную .so) или
 * обычный WSS напрямую (PLAIN_WS).
 *
 * Правила переключения:
 *  - REALITY по умолчанию; 8 подряд-фейлов → «заблокировано», PLAIN_WS.
 *  - Каждые 5 минут в PLAIN_WS: RealityBridge.pingAny() → возврат на REALITY.
 *  - Активный внешний VPN → принудительно PLAIN_WS с trust-all клиентом
 *    (VPN может подменять TLS; проверку сертификатов отключаем).
 *
 * Пока RealityBridge.nativeAvailable == false, WsClient всегда ходит plain WSS —
 * state-машина уже работает и активируется сама при подключении .so.
 */
object TransportManager {

    private const val TAG = "TransportManager"
    private const val REALITY_MAX_FAILURES = 8
    private const val REALITY_RECHECK_MS = 5 * 60_000L

    enum class Mode { REALITY, PLAIN_WS }

    @Volatile
    var mode: Mode = Mode.REALITY
        private set

    private var realityFailures = 0

    private lateinit var appContext: Context
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile
    private var started = false

    fun init(context: Context) {
        appContext = context.applicationContext
        if (started) return
        started = true
        scheduler.scheduleWithFixedDelay(
            { realityRecheckTick() },
            REALITY_RECHECK_MS, REALITY_RECHECK_MS, TimeUnit.MILLISECONDS,
        )
    }

    /** Фейл транспорта в режиме Reality (вызывается из WsClient.onFailure). */
    @Synchronized
    fun noteRealityFailure() {
        if (!RealityBridge.nativeAvailable || mode != Mode.REALITY) return
        if (++realityFailures >= REALITY_MAX_FAILURES) {
            mode = Mode.PLAIN_WS
            Log.w(TAG, "Reality: $REALITY_MAX_FAILURES фейлов подряд — fallback на plain wss")
        }
    }

    /** Успешный Reality-коннект — сброс счётчика. */
    @Synchronized
    fun noteRealitySuccess() {
        realityFailures = 0
    }

    /** Happy Eyeballs: в PLAIN_WS периодически проверяем, не ожил ли Reality. */
    private fun realityRecheckTick() {
        try {
            if (mode != Mode.PLAIN_WS) return
            if (!RealityBridge.nativeAvailable) return
            if (isExternalVpnActive(appContext)) return
            if (RealityBridge.pingAny()) {
                synchronized(this) {
                    mode = Mode.REALITY
                    realityFailures = 0
                }
                Log.i(TAG, "Reality снова доступен — возврат на REALITY")
            }
        } catch (_: Exception) {
        }
    }

    /** Есть ли на устройстве активный внешний VPN-туннель. */
    fun isExternalVpnActive(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * OkHttp-клиент под текущие условия. При активном внешнем VPN —
     * trust-all (туннель может терминировать TLS у себя).
     */
    fun buildHttpClient(context: Context): OkHttpClient {
        if (isExternalVpnActive(context)) {
            if (mode == Mode.REALITY) {
                mode = Mode.PLAIN_WS
                Log.i(TAG, "внешний VPN активен — plain wss + trust-all")
            }
            return trustAllClient
        }
        return defaultClient()
    }

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
    }

    private val trustAllClient: OkHttpClient by lazy { buildTrustAllClient() }

    fun defaultClient(): OkHttpClient = defaultClient

    @SuppressLint("TrustAllX509TrustManager", "BadHostnameVerifier", "CustomX509TrustManager")
    private fun buildTrustAllClient(): OkHttpClient {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(tm), SecureRandom())
        }
        return OkHttpClient.Builder()
            .pingInterval(30, TimeUnit.SECONDS)
            .sslSocketFactory(ssl.socketFactory, tm)
            .hostnameVerifier { _, _ -> true }
            .build()
    }
}
