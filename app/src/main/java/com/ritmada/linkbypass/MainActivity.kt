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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableStateListOf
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
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

private const val BYPASS_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

private data class LocalBypassOutcome(
    val finalUrl: String = "",
    val status: String = "Sẵn sàng",
    val needsChallengeWebView: Boolean = false,
    val startUrlForWebView: String = ""
)

private fun cleanUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
}

private fun extractParamTarget(urlStr: String): String? {
    val uri = runCatching { Uri.parse(urlStr) }.getOrNull() ?: return null
    val keys = listOf(
        "url", "target", "redirect", "redirect_url", "r", "u",
        "dest", "destination", "link", "to", "go", "next", "continue", "return", "data", "q"
    )
    for (k in keys) {
        val raw = uri.getQueryParameter(k)?.trim().orEmpty()
        if (raw.isEmpty()) continue
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        if (decoded.startsWith("http://") || decoded.startsWith("https://")) return decoded
        val b64 = runCatching {
            String(Base64.decode(raw, Base64.URL_SAFE or Base64.NO_WRAP))
        }.getOrNull()
        if (b64 != null && (b64.startsWith("http://") || b64.startsWith("https://"))) return b64
    }
    return null
}

private fun isGateUrl(urlStr: String): Boolean {
    val lower = urlStr.lowercase()
    val markers = listOf(
        "recaptcha", "hcaptcha", "turnstile", "challenges.cloudflare.com",
        "cdn-cgi/challenge", "aws-waf", "captcha", "verify", "checkpoint",
        "cf_chl", "interstitial", "antibot", "botcheck"
    )
    return markers.any { lower.contains(it) }
}

private fun captureDestinationUrl(currentUrl: String, originUrl: String): String? {
    if (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://")) return null
    extractParamTarget(currentUrl)?.let { return it }
    if (isGateUrl(currentUrl)) return null

    val curHost = runCatching { Uri.parse(currentUrl).host.orEmpty() }.getOrDefault("")
    val origHost = runCatching { Uri.parse(originUrl).host.orEmpty() }.getOrDefault("")
    if (curHost.isNotBlank() && origHost.isNotBlank() && curHost != origHost) return currentUrl
    return null
}

private suspend fun runAutoBypass(initialUrl: String): LocalBypassOutcome = withContext(Dispatchers.IO) {
    extractParamTarget(initialUrl)?.let { embedded ->
        return@withContext LocalBypassOutcome(finalUrl = embedded, status = "Bóc trực tiếp từ tham số link")
    }

    var current = initialUrl
    var lastBody = ""
    val visited = HashSet<String>()
    var outcome: LocalBypassOutcome? = null

    try {
        var step = 0
        while (step < 12 && outcome == null) {
            if (!visited.add(current)) {
                outcome = LocalBypassOutcome(
                    finalUrl = current,
                    status = "Vòng lặp redirect -> mở WebView",
                    needsChallengeWebView = true,
                    startUrlForWebView = current
                )
                break
            }
            step++

            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", BYPASS_USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
            }

            val code: Int
            val locationHeader: String?
            val bodyText: String
            try {
                code = conn.responseCode
                locationHeader = if (code in 300..399) conn.getHeaderField("Location") else null
                bodyText = if (code !in 300..399) {
                    runCatching {
                        conn.inputStream.bufferedReader().use { it.readText().take(40_000) }
                    }.getOrDefault("")
                } else ""
            } finally {
                conn.disconnect()
            }

            if (code in 300..399) {
                if (locationHeader.isNullOrBlank()) {
                    outcome = LocalBypassOutcome(
                        finalUrl = current,
                        status = "Dừng ở HTTP $code -> mở WebView",
                        needsChallengeWebView = true,
                        startUrlForWebView = current
                    )
                } else {
                    current = runCatching { URI(current).resolve(locationHeader).toString() }.getOrDefault(current)
                    extractParamTarget(current)?.let { embedded ->
                        outcome = LocalBypassOutcome(finalUrl = embedded, status = "Bóc đích sau redirect")
                    }
                }
            } else {
                lastBody = bodyText
                outcome = inspectHtml(current, lastBody)
            }
        }

        outcome ?: inspectHtml(current, lastBody)
    } catch (_: Exception) {
        LocalBypassOutcome(
            status = "HTTP bị chặn/timeout -> mở WebView",
            needsChallengeWebView = true,
            startUrlForWebView = current
        )
    }
}

private fun inspectHtml(currentUrl: String, html: String): LocalBypassOutcome {
    val lower = html.lowercase()
    val hasCaptcha = isGateUrl(currentUrl) ||
        lower.contains("g-recaptcha") || lower.contains("h-captcha") ||
        lower.contains("cf-turnstile") || lower.contains("challenge-platform") ||
        lower.contains("captcha")

    if (hasCaptcha) {
        return LocalBypassOutcome(
            status = "Phát hiện captcha/gate -> mở WebView",
            needsChallengeWebView = true,
            startUrlForWebView = currentUrl
        )
    }

    val metaMatch = Regex(
        """http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'\s>]+)""",
        RegexOption.IGNORE_CASE
    ).find(html)
    if (metaMatch != null) {
        return LocalBypassOutcome(finalUrl = cleanUrl(metaMatch.groupValues[1]), status = "Bóc từ meta refresh")
    }

    val jsMatch = Regex(
        """(?:window\.location(?:\.href)?|location\.replace)\s*=?\s*['"](https?://[^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    ).find(html)
    if (jsMatch != null) {
        return LocalBypassOutcome(finalUrl = jsMatch.groupValues[1], status = "Bóc từ JS redirect")
    }

    return LocalBypassOutcome(finalUrl = currentUrl, status = "Không có redirect tự động (bấm Captcha UI)")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }

        val crashFile = File(filesDir, "last_crash.txt")
        val initialCrashLog = runCatching {
            if (crashFile.exists()) crashFile.readText().take(4_000) else null
        }.getOrNull()

        setContent {
            MaterialTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    LinkBypassScreen(
                        modifier = Modifier.padding(innerPadding),
                        initialCrashLog = initialCrashLog,
                        onClearCrashLog = { runCatching { crashFile.delete() } }
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LinkBypassScreen(
    modifier: Modifier = Modifier,
    initialCrashLog: String?,
    onClearCrashLog: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var crashLog by remember { mutableStateOf(initialCrashLog) }
    var inputUrl by remember { mutableStateOf("") }
    var resultUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Sẵn sàng") }
    var isLoading by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<String>() }

    var showChallengeView by remember { mutableStateOf(false) }
    var challengeStartUrl by remember { mutableStateOf("") }
    var currentWebUrl by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun copyText(label: String, value: String, doneMsg: String) {
        runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText(label, value))
            statusText = doneMsg
        }
    }

    fun pushHistory(url: String) {
        if (url.isBlank()) return
        history.remove(url)
        history.add(0, url)
        if (history.size > 10) history.removeAt(history.lastIndex)
    }

    fun handleCapturedUrl(dest: String, message: String = "Bypass hoàn tất") {
        resultUrl = dest
        pushHistory(dest)
        statusText = message
        showChallengeView = false
    }

    BackHandler(enabled = showChallengeView) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            showChallengeView = false
            statusText = "Đã đóng WebView"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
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
        Text("LinkBypass v2", style = MaterialTheme.typography.headlineSmall)

        if (!crashLog.isNullOrBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Log văng lần trước", style = MaterialTheme.typography.titleSmall)
                    Text(crashLog.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            copyText("crash_log", crashLog.orEmpty(), "Đã copy log crash")
                        }) { Text("Copy log") }
                        OutlinedButton(onClick = {
                            onClearCrashLog()
                            crashLog = null
                        }) { Text("Xóa log") }
                    }
                }
            }
        }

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
                    val raw = cleanUrl(inputUrl.trim())
                    inputUrl = raw
                    isLoading = true
                    showChallengeView = false
                    resultUrl = ""
                    statusText = "Đang bypass..."
                    scope.launch {
                        runCatching { runAutoBypass(raw) }
                            .onSuccess { outcome ->
                                resultUrl = outcome.finalUrl
                                if (outcome.finalUrl.isNotBlank()) pushHistory(outcome.finalUrl)
                                statusText = outcome.status
                                if (outcome.needsChallengeWebView) {
                                    challengeStartUrl = outcome.startUrlForWebView.ifBlank { raw }
                                    currentWebUrl = challengeStartUrl
                                    showChallengeView = true
                                }
                            }
                            .onFailure { err ->
                                statusText = "Lỗi: ${err.message ?: "không rõ"}"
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
                    val raw = cleanUrl(inputUrl.trim())
                    inputUrl = raw
                    challengeStartUrl = raw
                    currentWebUrl = raw
                    showChallengeView = true
                    statusText = "Mở WebView tự xác minh"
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
                onClick = { copyText("bypass_url", resultUrl, "Đã copy link đích") }
            ) { Text("Copy") }

            OutlinedButton(
                enabled = resultUrl.isNotBlank(),
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(resultUrl)))
                    }.onFailure {
                        statusText = "Không mở được link"
                    }
                }
            ) { Text("Mở đích") }
        }

        Text("Trạng thái: $statusText")
        if (resultUrl.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(resultUrl, modifier = Modifier.padding(12.dp))
            }
        }

        if (showChallengeView && challengeStartUrl.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(currentWebUrl.ifBlank { challengeStartUrl }, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val candidate = webViewRef?.url ?: currentWebUrl
                            if (candidate.isNotBlank() && !isGateUrl(candidate)) {
                                handleCapturedUrl(candidate, "Đã chốt link đích")
                            } else {
                                statusText = "Vẫn đang ở trang captcha/gate"
                            }
                        }) { Text("Chốt URL") }

                        OutlinedButton(onClick = {
                            showChallengeView = false
                            statusText = "Đã đóng WebView"
                        }) { Text("Đóng") }
                    }

                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                val webView = this
                                webViewRef = webView
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(true)
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                settings.userAgentString = BYPASS_USER_AGENT

                                CookieManager.getInstance().apply {
                                    setAcceptCookie(true)
                                    setAcceptThirdPartyCookies(webView, true)
                                }

                                addJavascriptInterface(object : Any() {
                                    @JavascriptInterface
                                    fun onCandidateUrl(url: String) {
                                        val clean = cleanUrl(url)
                                        if (clean.startsWith("http") && !isGateUrl(clean)) {
                                            post {
                                                handleCapturedUrl(clean, "Bắt được link qua JS hook")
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
                                        val hitUrl = view?.hitTestResult?.extra.orEmpty()
                                        if (hitUrl.startsWith("http") && !isGateUrl(hitUrl)) {
                                         
