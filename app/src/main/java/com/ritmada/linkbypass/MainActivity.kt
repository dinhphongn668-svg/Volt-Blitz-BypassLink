package com.ritmada.linkbypass

import android.annotation.SuppressLint; import android.content.*; import android.graphics.Bitmap; import android.net.Uri; import android.os.Bundle; import android.util.Base64
import android.webkit.CookieManager; import android.webkit.JavascriptInterface; import android.webkit.WebChromeClient; import android.webkit.WebResourceRequest; import android.webkit.WebSettings; import android.webkit.WebView; import android.webkit.WebViewClient
import androidx.activity.ComponentActivity; import androidx.activity.compose.*; import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable; import androidx.compose.foundation.layout.*; import androidx.compose.foundation.rememberScrollState; import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*; import androidx.compose.runtime.*; import androidx.compose.ui.Modifier; import androidx.compose.ui.platform.LocalContext; import androidx.compose.ui.unit.dp; import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*; import java.io.File; import java.net.HttpURLConnection; import java.net.URI; import java.net.URL; import java.net.URLDecoder

private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
private data class Outcome(val url: String = "", val st: String = "Sẵn sàng", val wv: Boolean = false, val start: String = "")
private fun cleanUrl(r: String) = r.trim().let { if (it.isEmpty()) "" else if (it.startsWith("http")) it else "https://$it" }
private fun hostOf(u: String) = runCatching { Uri.parse(u).host.orEmpty().lowercase() }.getOrDefault("")
private fun isGate(u: String) = listOf("recaptcha","hcaptcha","turnstile","challenges.cloudflare.com","cdn-cgi/challenge","aws-waf","captcha","verify","checkpoint","cf_chl","interstitial","antibot","botcheck").any { u.lowercase().contains(it) }
private fun isNoise(u: String) = listOf("googlesyndication","doubleclick","adservice","analytics","googletagmanager","facebook.net","clarity.ms","fonts.googleapis","gstatic",".css",".js",".png",".jpg",".jpeg",".webp",".gif",".svg",".woff").any { u.lowercase().contains(it) }
private fun paramTarget(u: String): String? {
    val uri = runCatching { Uri.parse(u) }.getOrNull() ?: return null
    for (k in listOf("url","target","redirect","redirect_url","r","u","dest","destination","link","to","go","next","continue","return","data","q")) {
        val raw = uri.getQueryParameter(k)?.trim().orEmpty(); if (raw.isEmpty()) continue
        val dec = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw); if (dec.startsWith("http")) return dec
        val b64 = runCatching { String(Base64.decode(raw, Base64.URL_SAFE or Base64.NO_WRAP)) }.getOrNull(); if (b64?.startsWith("http") == true) return b64
    }; return null
}
private fun inspectHtml(u: String, h: String): Outcome {
    val lo = h.lowercase()
    if (isGate(u) || listOf("g-recaptcha","h-captcha","cf-turnstile","challenge-platform","captcha").any { lo.contains(it) }) return Outcome(st = "Gate -> WebView", wv = true, start = u)
    Regex("""http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'\s>]+)""", RegexOption.IGNORE_CASE).find(h)?.let { return Outcome(cleanUrl(it.groupValues[1]), "Meta") }
    Regex("""(?:window\.location(?:\.href)?|location\.replace)\s*=?\s*['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE).find(h)?.let { return Outcome(it.groupValues[1], "JS") }
    return Outcome(st = "Cần qua gate trong WebView", wv = true, start = u)
}
private suspend fun bypass(init: String): Outcome = withContext(Dispatchers.IO) {
    paramTarget(init)?.let { return@withContext Outcome(it, "Param") }
    var cur = init; var body = ""; val seen = HashSet<String>(); var res: Outcome? = null
    try {
        var step = 0
        while (step < 12 && res == null) {
            if (!seen.add(cur)) { res = Outcome(st = "Loop -> WebView", wv = true, start = cur); break }; step++
            val c = (URL(cur).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false; connectTimeout = 10_000; readTimeout = 10_000; setRequestProperty("User-Agent", UA) }
            val code: Int; val loc: String?; val txt: String
            try { code = c.responseCode; loc = if (code in 300..399) c.getHeaderField("Location") else null; txt = if (code !in 300..399) runCatching { c.inputStream.bufferedReader().use { it.readText().take(40_000) } }.getOrDefault("") else "" } finally { c.disconnect() }
            if (code in 300..399) {
                if (loc.isNullOrBlank()) res = Outcome(st = "HTTP $code -> WebView", wv = true, start = cur)
                else { cur = runCatching { URI(cur).resolve(loc).toString() }.getOrDefault(cur); paramTarget(cur)?.let { res = Outcome(it, "Redirect") } }
            } else { body = txt; res = inspectHtml(cur, body) }
        }; res ?: inspectHtml(cur, body)
    } catch (_: Exception) { Outcome(st = "Timeout -> WebView", wv = true, start = cur) }
}
class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s); runCatching { enableEdgeToEdge() }
        val f = File(filesDir, "last_crash.txt"); val log = runCatching { if (f.exists()) f.readText().take(4_000) else null }.getOrNull()
        setContent { MaterialTheme { Scaffold(Modifier.fillMaxSize()) { p -> Screen(Modifier.padding(p), log) { runCatching { f.delete() } } } } }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Screen(mod: Modifier, initLog: String?, clearLog: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf(initLog) }; var inp by remember { mutableStateOf("") }; var out by remember { mutableStateOf("") }; var cand by remember { mutableStateOf("") }
    var st by remember { mutableStateOf("Sẵn sàng") }; var busy by remember { mutableStateOf(false) }; val hist = remember { mutableStateListOf<String>() }
    var showWv by remember { mutableStateOf(false) }; var startUrl by remember { mutableStateOf("") }; var curUrl by remember { mutableStateOf("") }; var wvRef by remember { mutableStateOf<WebView?>(null) }
    fun copy(v: String, m: String) { runCatching { ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("u", v)); st = m } }
    fun pushHist(u: String) { if (u.isNotBlank()) { hist.remove(u); hist.add(0, u); if (hist.size > 10) hist.removeAt(hist.lastIndex) } }
    fun noteCand(u: String) { val x = cleanUrl(u); if (x.startsWith("http") && !isGate(x) && !isNoise(x) && hostOf(x) != hostOf(startUrl)) cand = x }
    fun commit(u: String, m: String = "Đã chốt") { if (u.isNotBlank()) { pushHist(u); out = u; cand = ""; st = m; showWv = false } }
    BackHandler(showWv) { if (wvRef?.canGoBack() == true) wvRef?.goBack() else { showWv = false; st = "Đóng WebView" } }
    DisposableEffect(Unit) { onDispose { runCatching { wvRef?.stopLoading(); wvRef?.destroy() }; wvRef = null } }
    Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Text("LinkBypass", style = MaterialTheme.typography.headlineSmall)
        if (!log.isNullOrBlank()) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp)) { Text(log.orEmpty(), style = MaterialTheme.typography.bodySmall); FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { OutlinedButton({ copy(log.orEmpty(), "Đã copy log") }) { Text("Copy log") }; OutlinedButton({ clearLog(); log = null }) { Text("Xóa") } } } }
        OutlinedTextField(inp, { inp = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Link rút gọn / gate") })
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(enabled = !busy && inp.isNotBlank(), onClick = { val r = cleanUrl(inp); inp = r; busy = true; showWv = false; out = ""; cand = ""; st = "Đang chạy..."; scope.launch { runCatching { bypass(r) }.onSuccess { o -> st = o.st; if (o.url.isNotBlank() && !o.wv) commit(o.url, o.st); if (o.wv) { startUrl = o.start.ifBlank { r }; curUrl = startUrl; showWv = true } }.onFailure { st = "Lỗi: ${it.message}" }; busy = false } }) { Text(if (busy) "..." else "Bypass") }
            OutlinedButton(enabled = inp.isNotBlank(), onClick = { val r = cleanUrl(inp); inp = r; startUrl = r; curUrl = r; cand = ""; showWv = true; st = "WebView" }) { Text("Captcha UI") }
            OutlinedButton(enabled = out.isNotBlank(), onClick = { copy(out, "Đã copy") }) { Text("Copy") }
            OutlinedButton(enabled = out.isNotBlank(), onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(out))) } }) { Text("Mở") }
        }
        Text("Trạng thái: $st")
        if (out.isNotBlank()) Card(Modifier.fillMaxWidth()) { Text(out, Modifier.padding(10.dp)) }
        if (cand.isNotBlank()) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp)) { Text("Ứng viên: $cand", style = MaterialTheme.typography.bodySmall); FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Button({ commit(cand, "Dùng ứng viên") }) { Text("Dùng") }; OutlinedButton({ copy(cand, "Đã copy ứng viên") }) { Text("Copy") } } } }
        if (showWv && startUrl.isNotBlank()) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), Arrangement.spacedBy(8.dp)) {
                Text(curUrl.ifBlank { startUrl }, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button({ val c = wvRef?.url ?: curUrl; if (c.isNotBlank() && !isGate(c)) commit(c) else st = "Đang ở gate" }) { Text("Chốt URL") }
                    OutlinedButton({ val c = wvRef?.url ?: curUrl; if (c.isNotBlank()) copy(c, "Đã copy URL") }) { Text("Copy URL") }
                    OutlinedButton({ wvRef?.reload() }) { Text("Tải lại") }
                    OutlinedButton({ showWv = false; st = "Đóng" }) { Text("Đóng") }
                }
                AndroidView(
                    factory = { c ->
                        WebView(c).apply {
                            val wv = this; wvRef = wv
                            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.javaScriptCanOpenWindowsAutomatically = true; settings.setSupportMultipleWindows(true); settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW; settings.userAgentString = UA
                            CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(wv, true) }
                            addJavascriptInterface(object : Any() { @JavascriptInterface fun onCandidateUrl(u: String) { post { noteCand(u) } } }, "BypassBridge")
                            webChromeClient = object : WebChromeClient() { override fun onCreateWindow(v: WebView?, d: Boolean, g: Boolean, m: android.os.Message?): Boolean { val h = v?.hitTestResult?.extra.orEmpty(); if (h.startsWith("http")) { noteCand(h); v?.loadUrl(h) }; return false } }
                            webViewClient = object : WebViewClient() {
                                override fun onLoadResource(v: WebView?, u: String?) { val x = u.orEmpty(); if (!x.startsWith("http") || isNoise(x)) return; paramTarget(x)?.let { post { noteCand(it) } } }
                                override fun onPageStarted(v: WebView?, u: String?, f: Bitmap?) { val x = u.orEmpty(); curUrl = x; if (hostOf(x) != hostOf(startUrl) && !isGate(x)) noteCand(x) }
                                override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?): Boolean { val x = r?.url?.toString().orEmpty(); curUrl = x; if (hostOf(x) != hostOf(startUrl) && !isGate(x)) noteCand(x); return false }
                                override fun onPageFinished(v: WebView?, u: String?) { val x = u.orEmpty(); curUrl = x; v?.evaluateJavascript("(function(){const o=window.open;window.open=function(u){if(u&&typeof BypassBridge!=='undefined')BypassBridge.onCandidateUrl(String(u));return o.apply(this,arguments);};})();", null); if (hostOf(x) != hostOf(startUrl) && !isGate(x)) noteCand(x) }
                            }
                            loadUrl(startUrl)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(420.dp),
                    update = { if (it.url == null && startUrl.isNotBlank()) it.loadUrl(startUrl) }
                )
            }
        }
        if (hist.isNotEmpty()) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp)) { hist.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().clickable { out = it; copy(it, "Đã copy") }.padding(vertical = 4.dp)) } } }
    }
}
