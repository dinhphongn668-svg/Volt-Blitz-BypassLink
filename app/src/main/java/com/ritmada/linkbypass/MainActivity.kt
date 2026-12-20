package com.ritmada.linkbypass

import android.annotation.SuppressLint; import android.content.*; import android.graphics.Bitmap; import android.net.Uri; import android.os.Bundle; import android.util.Base64
import android.webkit.CookieManager; import android.webkit.JavascriptInterface; import android.webkit.WebChromeClient; import android.webkit.WebResourceRequest; import android.webkit.WebSettings; import android.webkit.WebView; import android.webkit.WebViewClient
import androidx.activity.ComponentActivity; import androidx.activity.compose.*; import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable; import androidx.compose.foundation.horizontalScroll; import androidx.compose.foundation.layout.*; import androidx.compose.foundation.rememberScrollState; import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*; import androidx.compose.runtime.*; import androidx.compose.ui.Modifier; import androidx.compose.ui.platform.LocalContext; import androidx.compose.ui.unit.dp; import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*; import java.io.File; import java.net.HttpURLConnection; import java.net.URI; import java.net.URL; import java.net.URLDecoder

private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
private data class Outcome(val url: String = "", val st: String = "Sẵn sàng", val wv: Boolean = false, val start: String = "")
private fun cleanUrl(r: String) = r.trim().let { if (it.isEmpty()) "" else if (it.startsWith("http")) it else "https://$it" }
private fun hostOf(u: String) = runCatching { Uri.parse(u).host.orEmpty().lowercase() }.getOrDefault("")
private fun isGate(u: String) = listOf("recaptcha","hcaptcha","turnstile","challenges.cloudflare.com","cdn-cgi/challenge","aws-waf","captcha","verify","checkpoint","cf_chl","interstitial","antibot","botcheck").any { u.lowercase().contains(it) }
private fun isAdOrAsset(u: String): Boolean {
    val lo = u.lowercase()
    return listOf("googlesyndication","doubleclick","adservice","analytics","googletagmanager","facebook.net","clarity.ms","fonts.googleapis","gstatic",".css",".js",".png",".jpg",".jpeg",".webp",".gif",".svg",".woff").any { lo.contains(it) }
}
private fun paramTarget(u: String): String? {
    val uri = runCatching { Uri.parse(u) }.getOrNull() ?: return null
    for (k in listOf("url","target","redirect","redirect_url","r","u","dest","destination","link","to","go","next","continue","return","data","q")) {
        val raw = uri.getQueryParameter(k)?.trim().orEmpty(); if (raw.isEmpty()) continue
        val dec = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw); if (dec.startsWith("http")) return dec
        val b64 = runCatching { String(Base64.decode(raw, Base64.URL_SAFE or Base64.NO_WRAP)) }.getOrNull(); if (b64?.startsWith("http") == true) return b64
    }; return null
}
private fun captureDest(cur: String, orig: String): String? {
    if (!cur.startsWith("http")) return null; paramTarget(cur)?.let { return it }; if (isGate(cur)) return null
    val ch = hostOf(cur); val oh = hostOf(orig)
    return if (ch.isNotBlank() && oh.isNotBlank() && ch != oh) cur else null
}
private fun inspectHtml(u: String, h: String): Outcome {
    val lo = h.lowercase()
    if (isGate(u) || listOf("g-recaptcha","h-captcha","cf-turnstile","challenge-platform","captcha").any { lo.contains(it) }) return Outcome(st = "Gate -> WebView", wv = true, start = u)
    Regex("""http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'\s>]+)""", RegexOption.IGNORE_CASE).find(h)?.let { return Outcome(cleanUrl(it.groupValues[1]), "Meta") }
    Regex("""(?:window\.location(?:\.href)?|location\.replace)\s*=?\s*['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE).find(h)?.let { return Outcome(it.groupValues[1], "JS") }
    return Outcome(u, "Không có redirect")
}
private suspend fun bypass(init: String): Outcome = withContext(Dispatchers.IO) {
    paramTarget(init)?.let { return@withContext Outcome(it, "Param") }
    var cur = init; var body = ""; val seen = HashSet<String>(); var res: Outcome? = null
    try {
        var step = 0
        while (step < 12 && res == null) {
            if (!seen.add(cur)) { res = Outcome(cur, "Loop", true, cur); break }; step++
            val c = (URL(cur).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false; connectTimeout = 10_000; readTimeout = 10_000; setRequestProperty("User-Agent", UA) }
            val code: Int; val loc: String?; val txt: String
            try { code = c.responseCode; loc = if (code in 300..399) c.getHeaderField("Location") else null; txt = if (code !in 300..399) runCatching { c.inputStream.bufferedReader().use { it.readText().take(40_000) } }.getOrDefault("") else "" } finally { c.disconnect() }
            if (code in 300..399) {
                if (loc.isNullOrBlank()) res = Outcome(cur, "HTTP $code", true, cur)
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
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Screen(mod: Modifier, initLog: String?, clearLog: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf(initLog) }; var inp by remember { mutableStateOf("") }; var out by remember { mutableStateOf("") }
    var st by remember { mutableStateOf("Sẵn sàng") }; var busy by remember { mutableStateOf(false) }; val hist = remember { mutableStateListOf<String>() }
    var showWv by remember { mutableStateOf(false) }; var startUrl by remember { mutableStateOf("") }; var curUrl by remember { mutableStateOf("") }; var wvRef by remember { mutableStateOf<WebView?>(null) }
    fun copy(v: String, m: String) { runCatching { ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("u", v)); st = m } }
    fun save(u: String, m: String = "Xong") { if (u.isNotBlank()) { hist.remove(u); hist.add(0, u); if (hist.size > 10) hist.removeAt(hist.lastIndex) }; out = u; st = m; showWv = false }
    BackHandler(showWv) { if (wvRef?.canGoBack() == true) wvRef?.goBack() else { showWv = false; st = "Đóng WebView" } }
    DisposableEffect(Unit) { onDispose { runCatching { wvRef?.stopLoading(); wvRef?.destroy() }; wvRef = null } }
    Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text("LinkBypass", style = MaterialTheme.typography.headlineSmall)
        if (!log.isNullOrBlank()) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), Arrangement.spacedBy(8.dp)) { Text(log.orEmpty(), style = MaterialTheme.typography.bodySmall); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton({ copy(log.orEmpty(), "Đã copy log") }) { Text("Copy log") }; OutlinedButton({ clearLog(); log = null }) { Text("Xóa") } } } }
        OutlinedTextField(inp, { inp = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Link rút gọn / gate") })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy && inp.isNotBlank(), onClick = { val r = cleanUrl(inp); inp = r; busy = true; showWv = false; out = ""; st = "Đang chạy..."; scope.launch { runCatching { bypass(r) }.onSuccess { o -> if (o.url.isNotBlank() && !o.wv) save(o.url, o.st) else st = o.st; if (o.wv) { startUrl = o.start.ifBlank { r }; curUrl = startUrl; showWv = true } }.onFailure { st = "Lỗi: ${it.message}" }; busy = false } }) { Text(if (busy) "..." else "Bypass") }
            OutlinedButton(enabled = inp.isNotBlank(), onClick = { val r = cleanUrl(inp); inp = r; startUrl = r; curUrl = r; showWv = true; st = "WebView" }) { Text("Captcha UI") }
            OutlinedButton(enabled = out.isNotBlank(), onClick = { copy(out, "Đã copy") }) { Text("Copy") }
            OutlinedButton(enabled = out.isNotBlank(), onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(out))) } }) { Text("Mở") }
        }
        Text("Trạng thái: $st")
        if (out.isNotBlank()) Card(Modifier.fillMaxWidth()) { Text(out, Modifier.padding(12.dp)) }
        if (showWv && startUrl.isNotBlank()) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), Arrangement.spacedBy(8.dp)) {
                Text(curUrl.ifBlank { startUrl }, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    Button({
                        val c = wvRef?.url ?: curUrl
                        when {
                            c.isBlank() || isGate(c) -> st = "Đang ở gate"
                            hostOf(c) == hostOf(startUrl) && paramTarget(c) == null -> st = "Vẫn ở link gốc, đi hết bước rồi chốt"
                            else -> save(c, "Đã chốt")
                        }
                    }) { Text("Chốt URL") }
                    OutlinedButton({ wvRef?.reload() }) { Text("Tải lại") }
                    OutlinedButton({ showWv = false; st = "Đóng" }) { Text("Đóng") }
                }
                AndroidView(
                    factory = { c ->
                        WebView(c).apply {
                            val wv = this; wvRef = wv
                            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.javaScriptCanOpenWindowsAutomatically = true; settings.setSupportMultipleWindows(true); settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW; settings.userAgentString = UA
                            CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(wv, true) }
                            addJavascriptInterface(object : Any() { @JavascriptInterface fun onCandidateUrl(u: String) { val x = cleanUrl(u); if (x.startsWith("http") && !isGate(x)) post { save(x, "JS hook") } } }, "BypassBridge")
                            webChromeClient = object : WebChromeClient() { override fun onCreateWindow(v: WebView?, d: Boolean, g: Boolean, m: android.os.Message?): Boolean { val h = v?.hitTestResult?.extra.orEmpty(); return if (h.startsWith("http") && !isGate(h)) { save(h, "Popup"); true } else false } }
                            webViewClient = object : WebViewClient() {
                                override fun onLoadResource(v: WebView?, u: String?) {
                                    val x = u.orEmpty()
                                    if (!x.startsWith("http") || isAdOrAsset(x)) return
                                    paramTarget(x)?.let { post { save(it, "Param resource") } }
                                }
                                override fun onPageStarted(v: WebView?, u: String?, f: Bitmap?) { val x = u.orEmpty(); curUrl = x; captureDest(x, startUrl)?.let { save(it, "Xong") } }
                                override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?): Boolean { val x = r?.url?.toString().orEmpty(); curUrl = x; val d = captureDest(x, startUrl); return if (d != null) { save(d, "Redirect"); true } else false }
                                override fun onPageFinished(v: WebView?, u: String?) { val x = u.orEmpty(); curUrl = x; v?.evaluateJavascript("(function(){const o=window.open;window.open=function(u){if(u&&typeof BypassBridge!=='undefined')BypassBridge.onCandidateUrl(String(u));return o.apply(this,arguments);};})();", null); captureDest(x, startUrl)?.let { save(it, "Hoàn tất") } }
                            }
                            loadUrl(startUrl)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(420.dp),
                    update = { if (it.url == null && startUrl.isNotBlank()) it.loadUrl(startUrl) }
                )
            }
        }
        if (hist.isNotEmpty()) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), Arrangement.spacedBy(6.dp)) { hist.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().clickable { out = it; copy(it, "Đã copy") }.padding(vertical = 4.dp)) } } }
    }
}
