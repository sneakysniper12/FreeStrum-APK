package com.strumlocal.mobile

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val pickAudioRequest = 4107

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(12, 18, 24)
        window.navigationBarColor = android.graphics.Color.rgb(12, 18, 24)
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        webView = WebView(this)
        webView.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        webView.settings.javaScriptEnabled = true
        webView.addJavascriptInterface(FreeStrumNetwork(), "FreeStrumNet")
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?) =
                request?.url?.let { assetLoader.shouldInterceptRequest(it) }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return false
                return url.host != "appassets.androidplatform.net"
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(webView: WebView?, filePathCallback: ValueCallback<Array<Uri>>?, fileChooserParams: FileChooserParams?): Boolean {
                this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                this@MainActivity.fileChooserCallback = filePathCallback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*" }
                startActivityForResult(intent, pickAudioRequest)
                return true
            }
        }
        setContentView(webView)
        if (savedInstanceState == null) webView.loadUrl("https://appassets.androidplatform.net/assets/index.html") else webView.restoreState(savedInstanceState)
    }

    private inner class FreeStrumNetwork {
        @JavascriptInterface fun request(url: String, method: String, body: String): String {
            var connection: HttpURLConnection? = null
            return try {
                val target = URL(url)
                require(target.protocol == "http" || target.protocol == "https")
                val conn = (target.openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 12000
                    readTimeout = 30000
                    setRequestProperty("Accept", "application/json")
                    val cookie = getSharedPreferences("freelist", MODE_PRIVATE).getString("cookie", null)
                    if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
                    if (body.isNotEmpty()) { doOutput = true; setRequestProperty("Content-Type", "application/json; charset=utf-8") }
                }
                connection = conn
                if (body.isNotEmpty()) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                conn.headerFields["Set-Cookie"]?.firstOrNull()?.substringBefore(";")?.let { cookie ->
                    getSharedPreferences("freelist", MODE_PRIVATE).edit().putString("cookie", cookie).apply()
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val response = stream?.bufferedReader()?.use { it.readText() } ?: ""
                JSONObject().put("status", code).put("body", response).toString()
            } catch (e: Exception) {
                JSONObject().put("status", 0).put("body", "").put("error", e.message ?: "Network error").toString()
            } finally { connection?.disconnect() }
        }
    }

    @Deprecated("Deprecated by Android, retained for broad WebView file chooser compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickAudioRequest) {
            val result = if (resultCode == RESULT_OK && data?.data != null) arrayOf(data.data!!) else null
            fileChooserCallback?.onReceiveValue(result)
            fileChooserCallback = null
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { webView.saveState(outState); super.onSaveInstanceState(outState) }
    @Deprecated("Deprecated by Android")
    override fun onBackPressed() { if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed() }
    override fun onDestroy() { if (::webView.isInitialized) webView.destroy(); super.onDestroy() }
}
