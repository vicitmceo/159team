package team159.cc.tw

import android.annotation.SuppressLint
import android.os.Bundle
import android.provider.Settings
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class TwWalletActivity : ComponentActivity() {

    companion object {
        @Volatile private var instance: TwWalletActivity? = null

        fun pushBalance() {
            val act = instance ?: return
            val js = "if(typeof updateBalance==='function')" +
                "updateBalance(${TwBalanceStore.sol},${TwBalanceStore.usd},${TwBalanceStore.usdt});"
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                try {
                    act.webView?.evaluateJavascript(js, null)
                } catch (_: Exception) {
                }
            }
        }
    }

    private var webView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        ctrl.hide(WindowInsetsCompat.Type.systemBars())
        ctrl.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        val wv = WebView(this)
        webView = wv
        setContentView(wv)
        instance = this

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString()
                return when {
                    "/api/tw/balance" in url ->
                        WebResourceResponse(
                            "application/json", "UTF-8",
                            TwBalanceStore.toJson().byteInputStream()
                        )
                    "/api/tw/register" in url ->
                        WebResourceResponse("application/json", "UTF-8", "{}".byteInputStream())
                    "/api/tw/history" in url ->
                        WebResourceResponse("application/json", "UTF-8", "[]".byteInputStream())
                    else -> null
                }
            }
        }

        val did = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        val safeDid = did.replace("\\", "\\\\").replace("'", "\\'")
        val rawHtml = try {
            assets.open("tw_main.html").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            finish()
            return
        }
        // Replace the URLSearchParams-based did initializer with the literal value so that
        // loadDataWithBaseURL (needed to avoid file:// fetch blocks) carries the device id.
        val patchedHtml = rawHtml.replace(
            "const did=(new URLSearchParams(location.search)).get('did')||'';",
            "const did='$safeDid';"
        )
        wv.loadDataWithBaseURL("https://localhost/", patchedHtml, "text/html", "UTF-8", null)

        // Prevent back — keep wallet visible
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Unit
        })
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
