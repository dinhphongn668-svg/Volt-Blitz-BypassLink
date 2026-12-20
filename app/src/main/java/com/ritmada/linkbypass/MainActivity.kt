package com.ritmada.linkbypass

import android.annotation.SuppressLint; import android.content.*; import android.graphics.Bitmap; import android.net.Uri; import android.os.Bundle; import android.util.Base64
import android.webkit.*; import androidx.activity.ComponentActivity; import androidx.activity.compose.*; import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*; import androidx.compose.foundation.*; import androidx.compose.foundation.layout.*; import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*; import androidx.compose.runtime.*; import androidx.compose.ui.Alignment; import androidx.compose.ui.Modifier; import androidx.compose.ui.draw.clip; import androidx.compose.ui.graphics.Brush; import androidx.compose.ui.platform.LocalContext; import androidx.compose.ui.unit.dp; import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*; import java.io.File; import java.net.HttpURLConnection; import java.net.URI; import java.net.URL; import java.net.URLDecoder

private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
private data class Outcome(val url: String = "", val st: String = "Sẵn sàng", val wv: Boolean = false, val start: String = "", val score: Int = 0)
private fun cleanUrl(r: String) = r.trim().let { if (it.isEmpty()) "" else if (it.startsWith("http")) it else "https://$it" }
private fun hostOf(u: String) = runCatching { Uri.parse(u).host.orEmpty().lowercase() }.getOrDefault("")
private fun isGate(u: String) = listOf("recaptcha","hcaptcha","turnstile","challenges.cloudflare.com","cdn-cgi/challenge","aws-waf","captcha","verify","checkpoint","cf_chl","interstitial","antibot","botcheck").any { u.lowercase().contains(it) }
private fun isNoise(u: String) = listOf("googlesyndication","doubleclick","adservice","analytics","googletagmanager","facebook.net","clarity.ms","fonts.googleapis","gstatic",".css",".js",".png",".jpg",".jpeg",".webp",".gif",".svg",".woff").any { u.lowercase().contains(it) }
private fun looksLikeExitPath(u: String) = listOf("/go","/out","/unlock","/get","/download","/claim","/redirect","/r/","/u/").any { u.lowercase().contains(it) }
private fun decodeCandidate(raw: String): String? {
    val d1 = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim()
    if (d1.startsWith("http://") || d1.startsWith("https://")) return d1
    val d2 = runCatching { URLDecoder.decode(d1, "UTF-8") }.getOrDefault(d1).trim()
    if (d2.startsWith("http://") || d2.startsWith("https://")) return d2
    for (flag in listOf(Base64.DEFAULT, Base64.URL_SAFE or Base64.NO_WRAP, Base64.NO_WRAP)) {
        val b = runCatching { String(Base64.decode(raw.replace('-', '+').replace('_', '/'), flag)).trim() }.getOrNull()
        if (b != null && (b.startsWith("http://") || b.startsWith("https://"))) return b
    }
    if (raw.matches(Regex("[0-9a-fA-F]{16,}")) && raw.length % 2 == 0) {
        val hex = runCatching { raw.chunked(2).map { it.toInt(16).toChar() }.joinToString("") }.getOrNull()
        if (hex != null && (hex.startsWith("http://") || hex.startsWith("https://"))) return hex
    }; return null
}
private fun paramTarget(u: String): String? {
    val uri = runCatching { Uri.parse(u) }.getOrNull() ?: return null
    for (k in listOf("url","target","redirect","redirect_url","r","u","dest","destination","link","to","go","next","continue","return","data","q","out","href")) {
        val v = uri.getQueryParameter(k)?.trim().orEmpty(); if (v.isEmpty()) continue
        decodeCandidate(v)?.let { return it }
    }; return null
}
private fun extractFromHtml(cur: String, h: String): String? {
    val origHost = hostOf(cur)
    val patterns = listOf(
        Regex("""http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'\s>]+)""", RegexOption.IGNORE_CASE),
        Regex("""(?:window\.location(?:\.href)?|location\.replace|location\.assign)\s*=?\s*['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE),
        Regex("""data-(?:url|href|target|redirect)=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""["'](?:url|target|redirect_url|destination|final_url|redirect)["']\s*:\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
    )
    for (p in patterns) {
        val m = p.find(h)?.groupValues?.getOrNull(1)?.let(::cleanUrl).orEmpty()
        if (m.startsWith("http") && !isGate(m) && !isNoise(m) && hostOf(m) != origHost) return m
    }; return null
}
private fun inspectHtml(u: String, h: String): Outcome {
    val lo = h.lowercase()
    extractFromHtml(u, h)?.let { return Outcome(it, "Bóc HTML/JS đích", score = 95) }
    val gate = isGate(u) || listOf("g-recaptcha","h-captcha","cf-turnstile","challenge-platform","captcha").any { lo.contains(it) }
    return if (gate) Outcome(st = "Captcha/Gate -> WebView", wv = true, start = u, score = 40) else Outcome(st = "Cần qua gate trong WebView", wv = true, start = u, score = 55)
}
private suspend fun bypass(init: String): Outcome = withContext(Dispatchers.IO) {
    paramTarget(init)?.let { return@withContext Outcome(it, "Bóc tham số trực tiếp", score = 100) }
    var cur = init; var body = ""; val seen = HashSet<String>(); var res: Outcome? = null
    try {
        var step = 0
        while (step < 16 && res == null) {
            if (!seen.add(cur)) { res = Outcome(st = "Loop -> WebView", wv = true, start = cur, score = 50); break }; step++
            val c = (URL(cur).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false; connectTimeout = 9_000; readTimeout = 9_000; setRequestProperty("User-Agent", UA); setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,*/*") }
            val code: Int; val loc: String?; val txt: String
            try { code = c.responseCode; loc = if (code in 300..399) c.getHeaderField("Location") else null; txt = if (code !in 300..399) runCatching { c.inputStream.bufferedReader().use { it.readText().take(80_000) } }.getOrDefault("") else "" } finally { c.disconnect() }
            if (code in 300..399) {
                if (loc.isNullOrBlank()) res = Outcome(st = "HTTP $code -> WebView", wv = true, start = cur, score = 45)
                else { cur = runCatching { URI(cur).resolve(loc).toString() }.getOrDefault(cur); paramTarget(cur)?.let { res = Outcome(it, "Redirect param", score = 95) } }
            } else { body = txt; res = inspectHtml(cur, body) }
        }; res ?: inspectHtml(cur, body)
    } catch (_: Exception) { Outcome(st = "Mạng chặn -> WebView", wv = true, start = cur, score = 35) }
}
class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s); runCatching { enableEdgeToEdge() }
        val f = File(filesDir, "last_crash.txt"); val log = runCatching { if (f.exists()) f.readText().take(4_000) else null }.getOrNull()
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Scaffold(Modifier.fillMaxSize()) { p -> AppRoot(Modifier.padding(p), log) { runCatching { f.delete() } } } } }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun AppRoot(mod: Modifier, initLog: String?, clearLog: () -> Unit) {
    val ctx = LocalContext.current; val prefs = remember { ctx.getSharedPreferences("linkbypass_prefs", Context.MODE_PRIVATE) }
    var savedName by remember { mutableStateOf(prefs.getString("user_name", "").orEmpty()) }
    var draftName by remember { mutableStateOf(savedName) }; var showSettings by remember { mutableStateOf(false) }
    AnimatedContent(targetState = savedName.isBlank(), label = "gate") { needName ->
        if (needName) {
            Box(mod.fillMaxSize().background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primaryContainer.copy(0.28f)))).padding(20.dp), Alignment.Center) {
                Card(modifier = Modifier.fillMaxWidth().animateContentSize(), shape = RoundedCornerShape(24.dp)) {
                    Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                        Text("Nhập tên để vào LinkBypass", style = MaterialTheme.typography.headlineSmall)
                        Text("Bắt buộc nhập tên trước khi sử dụng; tên sẽ được lưu cho lần sau.", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = draftName, onValueChange = { draftName = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Tên của bạn") })
                        Button(enabled = draftName.trim().length >= 2, onClick = { val clean = draftName.trim(); prefs.edit().putString("user_name", clean).apply(); savedName = clean }, modifier = Modifier.fillMaxWidth()) { Text("Lưu & Vào app") }
                    }
                }
            }
        } else {
            MainBypassScreen(mod, savedName, initLog, clearLog, showSettings, { showSettings = it }) { newName ->
                val clean = newName.trim(); if (clean.length >= 2) { prefs.edit().putString("user_name", clean).apply(); savedName = clean; draftName = clean }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MainBypassScreen(mod: Modifier, userName: String, initLog: String?, clearLog: () -> Unit, showSettings: Boolean, setShowSettings: (Boolean) -> Unit, onSaveName: (String) -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf(initLog) }; var inp by remember { mutableStateOf("") }; var out by remember { mutableStateOf("") }
    val cands = remember { mutableStateListOf<String>() }; var st by remember { mutableStateOf("Sẵn sàng") }; var score by remember { mutableStateOf(0) }; var busy by remember { mutableStateOf(false) }
    val hist = remember { mutableStateListOf<String>() }; var showWv by remember { mutableStateOf(false) }; var startUrl by remember { mutableStateOf("") }; var curUrl by remember { mutableStateOf("") }; var wvRef by remember { mutableStateOf<WebView?>(null) }
    var settingDraft by remember(showSettings) { mutableStateOf(userName) }
    fun copy(v: String, m: String) { runCatching { ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("u", v)); st = m } }
    fun pushHist(u: String) { if (u.isNotBlank()) { hist.remove(u); hist.add(0, u); if (hist.size > 15) hist.removeAt(hist.lastIndex) } }
    fun noteCand(u: String) {
        val x = paramTarget(u) ?: cleanUrl(u)
        if (!x.startsWith("http") || isGate(x) || isNoise(x)) return
        val diffHost = hostOf(x) != hostOf(startUrl) && hostOf(x) != hostOf(inp)
        if (diffHost || looksLikeExitPath(x)) { cands.remove(x); cands.add(0, x); if (cands.size > 6) cands.removeAt(cands.lastIndex) }
    }
    fun commit(u: String, m: String = "Đã chốt") { if (u.isNotBlank()) { pushHist(u); out = u; cands.clear(); score = 100; st = m; showWv = false } }
    BackHandler(showWv || showSettings) { if (showSettings) setShowSettings(false) else if (wvRef?.canGoBack() == true) wvRef?.goBack() else { showWv = false; st = "Đóng WebView" } }
    DisposableEffect(Unit) { onDispose { runCatching { wvRef?.stopLoading(); wvRef?.destroy() }; wvRef = null } }
    val hookJs = """
        (function(){
          if (window.__lbHooked) return; window.__lbHooked = true;
          const send = (u) => { try { if (u && typeof BypassBridge !== 'undefined') BypassBridge.onCandidateUrl(String(u)); } catch(_){} };
          const origOpen = window.open; window.open = function(u){ send(u); return origOpen.apply(this, arguments); };
          const origFetch = window.fetch;
          if (origFetch) window.fetch = function(){
            return origFetch.apply(this, arguments).then(async (res) => {
              try {
                const ct = res.headers.get('content-type') || '';
                if (ct.includes('json') || ct.includes('text')) {
                  const txt = await res.clone().text();
                  const m = txt.match(/https?:\/\/[^\s"'<>\\]+/g) || [];
                  m.slice(0, 5).forEach(send);
                }
              } catch(_){}
              return res;
            });
          };
          document.addEventListener('click', (e) => {
            const a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
            if (a && a.href) send(a.href);
          }, true);
        })();
    """.trimIndent()
    Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp).animateContentSize(), Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column { Text("LinkBypass Ultra", style = MaterialTheme.typography.headlineSmall); Text("Xin chào, $userName", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            OutlinedButton(onClick = { setShowSettings(!showSettings) }) { Text(if (showSettings) "Về chính" else "Setting") }
        }
        AnimatedVisibility(showSettings, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(12.dp), Arrangement.spacedBy(8.dp)) {
                    Text("Cài đặt tài khoản", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(value = settingDraft, onValueChange = { settingDraft = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Đổi tên") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(enabled = settingDraft.trim().length >= 2, onClick = { onSaveName(settingDraft); setShowSettings(false); st = "Đã đổi tên" }) { Text("Lưu tên") }
                        OutlinedButton(onClick = { hist.clear(); st = "Đã xóa lịch sử" }) { Text("Xóa lịch sử") }
                    }
                }
            }
        }
        AnimatedVisibility(!log.isNullOrBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Card(modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp)) { Text(log.orEmpty(), style = MaterialTheme.typography.bodySmall); FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { OutlinedButton(onClick = { copy(log.orEmpty(), "Đã copy log") }) { Text("Copy log") }; OutlinedButton(onClick = { clearLog(); log = null }) { Text("Xóa") } } } }
        }
        OutlinedTextField(value = inp, onValueChange = { inp = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Dán link rút gọn / gate / redirect") })
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(enabled = !busy && inp.isNotBlank(), onClick = { val r = cleanUrl(inp); inp = r; busy = true; showWv = false; out = ""; cands.clear(); score = 20; st = "Đang dò đa tầng..."; scope.launch { runCatching { bypass(r) }.onSuccess { o -> score = o.score; st = o.st; if (o.url.isNotBlank() && !o.wv) commit(o.url, o.st); if (o.wv) { startUrl = o.start.ifBlank { r }; curUrl = startUrl; showWv = true } }.onFailure { st = "Lỗi: ${it.message}" }; busy = false } }) { Text(if (busy) "Đang dò..." else "Bypass") }
            OutlinedButton(enabled = inp.isNotBlank(), onClick = { val r = cleanUrl(inp); inp = r; startUrl = r; curUrl = r; cands.clear(); showWv = true; st = "WebView" }) { Text("Captcha UI") }
            OutlinedButton(enabled = out.isNotBlank(), onClick = { copy(out, "Đã copy") }) { Text("Copy") }
            OutlinedButton(enabled = out.isNotBlank(), onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(out))) } }) { Text("Mở") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)))
        Text("Trạng thái: $st ($score%)")
        AnimatedVisibility(out.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) { Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) { Text(out, Modifier.padding(12.dp)) } }
        AnimatedVisibility(cands.isNotEmpty(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp)) {
                    Text("URL bắt được (${cands.size})", style = MaterialTheme.typography.titleSmall)
                    cands.forEach { u ->
                        Text(u, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { commit(u, "Dùng URL bắt") }) { Text("Dùng") }
                            OutlinedButton(onClick = { copy(u, "Đã copy") }) { Text("Copy") }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(showWv && startUrl.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(10.dp), Arrangement.spacedBy(8.dp)) {
                    Text(curUrl.ifBlank { startUrl }, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { val c = wvRef?.url ?: curUrl; if (c.isNotBlank() && !isGate(c)) commit(c) else st = "Đang ở gate" }) { Text("Chốt URL") }
                        OutlinedButton(onClick = { val c = wvRef?.url ?: curUrl; if (c.isNotBlank()) copy(c, "Đã copy URL") }) { Text("Copy URL") }
                        OutlinedButton(onClick = { wvRef?.reload() }) { Text("Tải lại") }
                        OutlinedButton(onClick = { showWv = false; st = "Đóng" }) { Text("Đóng") }
                    }
                    AndroidView(factory = { c ->
                        WebView(c).apply {
                            val wv = this; wvRef = wv; settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.javaScriptCanOpenWindowsAutomatically = true; settings.setSupportMultipleWindows(true); settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW; settings.userAgentString = UA
                            CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(wv, true) }
                            addJavascriptInterface(object : Any() { @JavascriptInterface fun onCandidateUrl(u: String) { post { noteCand(u) } } }, "BypassBridge")
                            webChromeClient = object : WebChromeClient() { override fun onCreateWindow(v: WebView?, d: Boolean, g: Boolean, m: android.os.Message?): Boolean { val h = v?.hitTestResult?.extra.orEmpty(); if (h.startsWith("http")) { noteCand(h); v?.loadUrl(h) }; return false } }
                            webViewClient = object : WebViewClient() {
                                override fun onLoadResource(v: WebView?, u: String?) { val x = u.orEmpty(); if (!x.startsWith("http") || isNoise(x)) return; paramTarget(x)?.let { post { noteCand(it) } } }
                                override fun onPageStarted(v: WebView?, u: String?, f: Bitmap?) { val x = u.orEmpty(); curUrl = x; noteCand(x) }
                                override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?): Boolean { val x = r?.url?.toString().orEmpty(); curUrl = x; noteCand(x); return false }
                                override fun onPageFinished(v: WebView?, u: String?) { val x = u.orEmpty(); curUrl = x; v?.evaluateJavascript(hookJs, null); noteCand(x) }
                            }
                            loadUrl(startUrl)
                        }
                    }, modifier = Modifier.fillMaxWidth().height(420.dp), update = { if (it.url == null && startUrl.isNotBlank()) it.loadUrl(startUrl) })
                }
            }
        }
        if (hist.isNotEmpty()) Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) { Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp)) { hist.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().clickable { out = it; copy(it, "Đã copy") }.padding(vertical = 4.dp)) } } }
    }
}
