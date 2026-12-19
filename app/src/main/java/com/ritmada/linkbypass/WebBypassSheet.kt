package com.ritmada.linkbypass

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private class BypassBridge(private val onFound: (String) -> Unit) {
    @JavascriptInterface
    fun reportUrl(url: String) {
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            onFound(url)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebBypassPanel(
    startUrl: String,
    onCapturedUrl: (String) -> Unit,
    onClose: () -> Unit
) {
    var liveUrl by remember { mutableStateOf(startUrl) }
    var progress by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Web Bypass (JS/Redirect Hook)", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text("Đóng") }
        }

        LinearProgressIndicator(
            progress = { progress / 100f },
            modifier = Modifier.fillMaxWidth()
        )
        Text("URL hiện tại: $liveUrl", style = MaterialTheme.typography.bodySmall)

        AndroidView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString =
                        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"
                    addJavascriptInterface(BypassBridge { found ->
                        if (found != startUrl && !found.contains("turnstile", true)) {
                            post { onCapturedUrl(found) }
                        }
                    }, "BypassBridge")
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress = newProgress
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val u = request?.url?.toString() ?: return false
                            liveUrl = u
                            if (!u.startsWith("http", true)) {
                                onCapturedUrl(u)
                                return true
                            }
                            return false
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            url?.let { liveUrl = it }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            url?.let { liveUrl = it }
                            view?.evaluateJavascript(
                                """
                                (function(){
                                  const links = Array.from(document.querySelectorAll('a[href]'));
                                  for (const a of links) {
                                    const h = a.href || '';
                                    if (h.includes('go') || h.includes('getlink') || h.includes('download') || a.id.includes('btn')) {
                                      window.BypassBridge.reportUrl(h);
                                    }
                                  }
                                })();
                                """.trimIndent(),
                                null
                            )
                        }
                    }
                    loadUrl(LinkResolver.normalizeUrl(startUrl))
                }
            }
        )

        Button(
            onClick = { onCapturedUrl(liveUrl) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Lấy URL hiện tại làm đích")
        }
    }
}
