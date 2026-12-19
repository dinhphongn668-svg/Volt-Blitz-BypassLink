package com.ritmada.linkbypass

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

private const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    LinkBypassScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

private data class BypassOutcome(
    val finalUrl: String = "",
    val status: String = "Sẵn sàng",
    val needsChallengeWebView: Boolean = false,
    val startUrlForWebView: String = ""
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LinkBypassScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var inputUrl by remember { mutableStateOf("") }
    var resultUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Sẵn sàng") }
    var isLoading by remember { mutableStateOf(false) }

    var showChallengeView by remember { mutableStateOf(false) }
    var challengeStartUrl by remember { mutableStateOf("") }
    var currentWebUrl by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("LinkBypass", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = inputUrl,
            onValueChange = { inputUrl = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Dán link rút gọn / gate / redirect") }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !isLoading && inputUrl.isNotBlank(),
                onClick = {
                    val raw = normalizeUrl(inputUrl.trim())
                    inputUrl = raw
                    isLoading = true
                    showChallengeView = false
                    resultUrl = ""
                    statusText = "Đang bypass tự động..."
                    scope.launch {
                        val outcome = bypassAuto(raw)
                        resultUrl = outcome.finalUrl
                        statusText = outcome.status
                        if (outcome.needsChallengeWebView) {
                            challengeStartUrl = outcome.startUrlForWebView.ifBlank { raw }
                            currentWebUrl = challengeStartUrl
                            showChallengeView = true
                        }
                        isLoading = false
                    }
                }
            ) {
                Text(if (isLoading) "Đang chạy..." else "Bypass")
            }

            OutlinedButton(
                enabled = inputUrl.isNotBlank(),
                onClick = {
                    val raw = normalizeUrl(inputUrl.trim())
                    inputUrl = raw
                    challengeStartUrl = raw
                    currentWebUrl = raw
                    showChallengeView = true
                    statusText = "Mở WebView để tự xác minh captcha"
                }
            ) {
                Text("Captcha UI")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                enabled = resultUrl.isNotBlank(),
                onClick = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("bypass_url", resultUrl))
                    statusText = "Đã copy link đích"
                }
            ) {
                Text("Copy")
            }

            OutlinedButton(
                enabled = resultUrl.isNotBlank(),
                onClick = {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resultUrl))
                        context.startActivity(intent)
                    }.onFailure {
                        statusText = "Không mở được link"
                    }
                }
            ) {
                Text("Mở đích")
            }
        }

        Text("Trạng thái: $statusText")
        if (resultUrl.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = resultUrl,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        if (showChallengeView && challengeStartUrl.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Xác minh captcha/gate (app tự bắt link đích khi qua khỏi gate):",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = currentWebUrl.ifBlank { challengeStartUrl },
                        style = MaterialTheme.typography.bodySmall
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val candidate = webViewRef?.url ?: currentWebUrl
                            if (candidate.isNotBlank() && !isChallengeOrGateUrl(candidate)) {
                                resultUrl = candidate
                                statusText = "Đã chốt link đích từ WebView"
                                showChallengeView = false
                            } else {
                                statusText = "Vẫn đang ở trang captcha/gate"
                            }
                        }) {
                            Text("Chốt URL")
                        }

                        OutlinedButton(onClick = {
                            showChallengeView = false
                            statusText = "Đã đóng WebView"
                        }) {
                            Text("Đóng")
                        }
                    }

                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewRef = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(true)
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                settings.userAgentString = MOBILE_UA

                                val cookieManager = CookieManager.getInstance()
                                cookieManager.setAcceptCookie(true)
                                cookieManager.setAcceptThirdPartyCookies(this, true)

                                addJavascriptInterface(object : Any() {
                                    @JavascriptInterface
                                    fun onCandidateUrl(url: String) {
                                        val clean = normalizeUrl(url)
                                        if (clean.startsWith("http") && !isChallengeOrGateUrl(clean)) {
                                            post {
                                                resultUrl = clean
                                                statusText = "Bắt được link đích qua JS hook"
                                                showChallengeView = false
                                            }
                                        }
                                    }
                                }, "BypassBridge")

                                webChromeClient = object : WebChromeClient() {
                                    override fun onCreateWindow(
                                        view: WebView?,
                                        isDialog: Boolean,
                                        isUserGesture: Boolean,
                                        resultMsg: android.os.Message?
                                    ): Boolean {
                                        val transport = resultMsg?.obj as? WebView.WebViewTransport
                                        val temp = WebView(ctx)
                                        temp.webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                v: WebView?,
                                                request: WebResourceRequest?
                                            ): Boolean {
                                                val target = request?.url?.toString().orEmpty()
                                                if (target.startsWith("http") && !isChallengeOrGateUrl(target)) {
                                                    resultUrl = target
                                                    statusText = "Bắt được link từ popup"
                                                    showChallengeView = false
                                                    return true
                                                }
                                                return false
                                            }
                                        }
                                        transport?.webView = temp
                                        resultMsg?.sendToTarget()
                                        return true
                                    }
                                }

                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        val u = url.orEmpty()
                                        currentWebUrl = u
                                        tryCaptureDestination(u, challengeStartUrl)?.let { dest ->
                                            resultUrl = dest
                                            statusText = "Bypass thành công sau captcha"
                                            showChallengeView = false
                                        }
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val u = request?.url?.toString().orEmpty()
                                        currentWebUrl = u
                                        tryCaptureDestination(u, challengeStartUrl)?.let { dest ->
                                            resultUrl = dest
                                            statusText = "Bắt được redirect đích"
                                            showChallengeView = false
                                            return true
                                        }
                                        return false
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        val u = url.orEmpty()
                                        currentWebUrl = u
                                        view?.evaluateJavascript(
                                            """
                                            (function() {
                                              const origOpen = window.open;
                                              window.open = function(u) {
                                                if (u && typeof BypassBridge !== 'undefined') {
                                                  BypassBridge.onCandidateUrl(String(u));
                                                }
                                                return origOpen.apply(this, arguments);
                                              };
                                              const meta = document.querySelector('meta[http-equiv="refresh"]');
                                              if (meta && meta.content) {
                                                const m = meta.content.match(/url=(.+)/i);
                                                if (m && m[1] && typeof BypassBridge !== 'undefined') {
                                                  BypassBridge.onCandidateUrl(m[1].trim().replace(/^['"]|['"]$/g, ''));
                                                }
                                              }
                                            })();
                                            """.trimIndent(),
                                            null
                                        )
                                        tryCaptureDestination(u, challengeStartUrl)?.let { dest ->
                                            resultUrl = dest
                                            statusText = "Bypass hoàn tất"
                                            showChallengeView = false
                                        }
                                    }
                                }
                                loadUrl(challengeStartUrl)
                            }
                        },
                        update = { view ->
                            if (view.url != challengeStartUrl && currentWebUrl == challengeStartUrl && view.url == null) {
                                view.loadUrl(challengeStartUrl)
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun normalizeUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
}

private fun extractEmbeddedTarget(urlStr: String): String? {
    val uri = runCatching { Uri.parse(urlStr) }.getOrNull() ?: return null
    val keys = listOf(
        "url", "target", "redirect", "redirect_url", "r", "u",
        "dest", "destination", "link", "to", "go", "next", "continue", "return", "data"
    )
    for (k in keys) {
        val raw = uri.getQueryParameter(k)?.trim().orEmpty()
        if (raw.isEmpty()) continue
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        if (decoded.startsWith("http://") || decoded.startsWith("https://")) {
            return decoded
        }
        val b64 = runCatching {
            String(Base64.decode(raw, Base64.URL_SAFE or Base64.NO_WRAP))
        }.getOrNull()
        if (b64 != null && (b64.startsWith("http://") || b64.startsWith("https://"))) {
            return b64
        }
    }
    return null
}

private fun isChallengeOrGateUrl(urlStr: String): Boolean {
    val lower = urlStr.lowercase()
    val markers = listOf(
        "recaptcha", "hcaptcha", "turnstile", "challenges.cloudflare.com",
        "cdn-cgi/challenge", "aws-waf", "captcha", "verify", "checkpoint", "cf_chl"
    )
    return markers.any { lower.contains(it) }
}

private fun tryCaptureDestination(currentUrl: String, originUrl: String): String? {
    if (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://")) return null
    extractEmbeddedTarget(currentUrl)?.let { return it }
    if (isChallengeOrGateUrl(currentUrl)) return null

    val curHost = runCatching { Uri.parse(currentUrl).host.orEmpty() }.getOrDefault("")
    val origHost = runCatching { Uri.parse(originUrl).host.orEmpty() }.getOrDefault("")
    if (curHost.isNotBlank() && origHost.isNotBlank() && curHost != origHost) {
        return currentUrl
    }
    return null
}

private suspend fun bypassAuto(initialUrl: String): BypassOutcome = withContext(Dispatchers.IO) {
    extractEmbeddedTarget(initialUrl)?.let { embedded ->
        return@withContext BypassOutcome(
            finalUrl = embedded,
            status = "Bóc trực tiếp từ tham số link"
        )
    }

    var current = initialUrl
    var lastBody = ""

    try {
        repeat(12) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", MOBILE_UA)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
            }
