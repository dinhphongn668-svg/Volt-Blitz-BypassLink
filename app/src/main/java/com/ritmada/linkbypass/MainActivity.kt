package com.ritmada.linkbypass

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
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
import kotlinx.coroutines.launch
import java.io.File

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
                    val raw = normalizeUrl(inputUrl.trim())
                    inputUrl = raw
                    isLoading = true
                    showChallengeView = false
                    resultUrl = ""
                    statusText = "Đang bypass..."
                    scope.launch {
                        runCatching { bypassAuto(raw) }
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
                    val raw = normalizeUrl(inputUrl.trim())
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
                            if (candidate.isNotBlank() && !isChallengeOrGateUrl(candidate)) {
                                resultUrl = candidate
                                pushHistory(candidate)
                                statusText = "Đã chốt link đích"
                                showChallengeView = false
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
                                webViewRef = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(true)
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                settings.userAgentString = MOBILE_UA

                                CookieManager.getInstance().apply {
                                    setAcceptCookie(true)
                                    setAcceptThirdPartyCookies(this@apply, true)
                                }

                                addJavascriptInterface(object : Any() {
                                    @JavascriptInterface
                                    fun onCandidateUrl(url: String) {
                                        val clean = normalizeUrl(url)
                                        if (clean.startsWith("http") && !isChallengeOrGateUrl(clean)) {
                                            post {
                                                resultUrl = clean
                                                pushHistory(clean)
                                                statusText = "Bắt được link qua JS hook"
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
                                        val hitUrl = view?.hitTestResult?.extra.orEmpty()
                                        if (hitUrl.startsWith("http") && !isChallengeOrGateUrl(hitUrl)) {
                                            resultUrl = hitUrl
                                            pushHistory(hitUrl)
                                            statusText = "Bắt được link popup"
                                            showChallengeView = false
                                            return true
                                        }
                                        return false
                                    }
                                }

                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        val u = url.orEmpty()
                                        currentWebUrl = u
                                        tryCaptureDestination(u, challengeStartUrl)?.let { dest ->
                                            resultUrl = dest
                                            pushHistory(dest)
                                            statusText = "Bypass xong sau captcha"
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
                                            pushHistory(dest)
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
                                            })();
                                            """.trimIndent(),
                                            null
                                        )
                                        tryCaptureDestination(u, challengeStartUrl)?.let { dest ->
                                            resultUrl = dest
                                            pushHistory(dest)
                                            statusText = "Bypass hoàn tất"
                                            showChallengeView = false
                                        }
                                    }
                                }
                                loadUrl(challengeStartUrl)
                            }
                        },
                        update = { view ->
                            if (view.url == null && challengeStartUrl.isNotBlank()) {
                                view.loadUrl(challengeStartUrl)
                            }
                        }
                    )
                }
            }
        }

        if (history.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Lịch sử link đích", style = MaterialTheme.typography.titleSmall)
                    history.forEach { item ->
                        Text(
                            text = item,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    resultUrl = item
                                    copyText("history_url", item, "Đã copy từ lịch sử")
                                }
                                .padding(vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
