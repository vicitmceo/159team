package team159.cc

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity

class WebViewActivity : ComponentActivity() {

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val url = intent.getStringExtra(EXTRA_URL)
            ?: BuildConfig.WEBVIEW_URL.takeIf { it.isNotBlank() }
            ?: run { finish(); return }

        val webView = try {
            WebView(this).also { wv ->
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.loadWithOverviewMode = true
                wv.settings.useWideViewPort = true
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false
                }
                wv.loadUrl(url)
            }
        } catch (_: Exception) {
            finish()
            return
        }
        setContentView(webView)
    }

    companion object {
        const val EXTRA_URL = "extra_url"
    }
}
