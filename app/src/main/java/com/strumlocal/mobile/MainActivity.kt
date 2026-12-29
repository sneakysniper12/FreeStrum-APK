package com.strumlocal.mobile

import android.app.Activity
import android.print.PrintAttributes
import android.print.PrintManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.util.Base64
import java.io.ByteArrayOutputStream
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val pickAudioRequest = 4107
    private val networkExecutor = Executors.newSingleThreadExecutor()

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(12, 18, 24)
        window.navigationBarColor = android.graphics.Color.rgb(12, 18, 24)
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        webView = WebView(this)
        webView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = true
        webView.settings.mediaPlaybackRequiresUserGesture = false

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                webView,
                "FreeStrumNet",
                setOf("https://appassets.androidplatform.net")
            ) { _, message: WebMessageCompat, sourceOrigin, isMainFrame, replyProxy: JavaScriptReplyProxy ->
                // Never expose the authenticated native bridge to remote iframe content.
                if (!isMainFrame || sourceOrigin.scheme != "https" ||
                    sourceOrigin.host != "appassets.androidplatform.net") return@addWebMessageListener
                val payload = message.data ?: return@addWebMessageListener
                val request = try { JSONObject(payload) } catch (_: Exception) { return@addWebMessageListener }
                if (request.optString("action") == "printSheet") {
                    runOnUiThread { printSongSheet() }
                    return@addWebMessageListener
                }
                networkExecutor.execute {
                    val response = performNetworkRequest(payload)
                    runOnUiThread { replyProxy.postMessage(response) }
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?) =
                request?.url?.let { assetLoader.shouldInterceptRequest(it) }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                if (uri.host == "appassets.androidplatform.net") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    true
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                this@MainActivity.fileChooserCallback = filePathCallback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, pickAudioRequest)
                return true
            }
        }
        setContentView(webView)
        if (savedInstanceState == null) {
            webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    private fun printSongSheet() {
        try {
            val printManager = getSystemService(PRINT_SERVICE) as PrintManager
            val adapter = webView.createPrintDocumentAdapter("FreeStrum-song-sheet")
            val attributes = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setResolution(PrintAttributes.Resolution("fre strum", "PDF", 300, 300))
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()
            printManager.print("FreeStrum song sheet", adapter, attributes)
        } catch (_: Exception) {
            // Android displays its own print UI and handles Save as PDF.
        }
    }

    private fun performNetworkRequest(payload: String): String {
        var connection: HttpURLConnection? = null
        var requestId: Any? = null
        return try {
            val data = JSONObject(payload)
            requestId = data.opt("id")
            val target = URL(data.getString("url"))
            require(target.protocol == "http" || target.protocol == "https") {
                "Only HTTP and HTTPS server addresses are supported."
            }
            val method = data.optString("method", "GET").uppercase()
            require(method == "GET" || method == "POST") { "Unsupported request method." }

            val originKey = "cookie_" + target.protocol + "_" + target.host + "_" + target.port
            val conn = (target.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 12000
                readTimeout = 30000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                getSharedPreferences("freelist", MODE_PRIVATE)
                    .getString(originKey, null)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { setRequestProperty("Cookie", it) }
                if (data.has("body") && !data.isNull("body")) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            connection = conn
            if (data.has("body") && !data.isNull("body")) {
                conn.outputStream.use {
                    it.write(data.getJSONObject("body").toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            conn.getHeaderField("Set-Cookie")
                ?.substringBefore(";")
                ?.takeIf { it.startsWith("fl_session=") }
                ?.let { cookie ->
                    getSharedPreferences("freelist", MODE_PRIVATE)
                        .edit().putString(originKey, cookie).apply()
                }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val wantsBase64 = data.optString("responseType") == "base64" && code in 200..299
            val result = JSONObject().put("id", requestId).put("status", code)
            if (wantsBase64) {
                val output = ByteArrayOutputStream()
                stream?.use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 40 * 1024 * 1024) { "Audio file exceeds the 40 MB transfer limit." }
                        output.write(buffer, 0, count)
                    }
                }
                result.put("bodyBase64", Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
            } else {
                val response = stream?.bufferedReader()?.use { it.readText() } ?: ""
                result.put("body", response)
            }
            result.toString()
        } catch (e: Exception) {
            JSONObject()
                .put("id", requestId)
                .put("status", 0)
                .put("body", "")
                .put("error", e.message ?: "Network error")
                .toString()
        } finally {
            connection?.disconnect()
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

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated by Android")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        networkExecutor.shutdownNow()
        super.onDestroy()
    }
}
