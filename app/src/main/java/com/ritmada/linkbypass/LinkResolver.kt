package com.ritmada.linkbypass

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

data class ResolveResult(
    val finalUrl: String,
    val hops: List<String>,
    val note: String,
    val needsWebBypass: Boolean = false
)

object LinkResolver {

    private val paramKeys = listOf(
        "url", "u", "target", "dest", "destination", "redirect", "r", "link", "to", "next", "goto", "href", "out", "return"
    )

    private val metaRefreshRegex = Regex("""(?is)<meta[^>]*http-equiv\s*=\s*["']?refresh["']?[^>]*content\s*=\s*["'][^"']*url\s*=\s*([^"'\s;>]+)""")
    private val jsRedirectRegexes = listOf(
        Regex("""(?i)location\.replace\(\s*["']([^"']+)["']\s*\)"""),
        Regex("""(?i)location\.assign\(\s*["']([^"']+)["']\s*\)"""),
        Regex("""(?i)window\.location(?:\.href)?\s*=\s*["']([^"']+)["']"""),
        Regex("""(?i)top\.location(?:\.href)?\s*=\s*["']([^"']+)["']""")
    )
    private val base64BlobRegex = Regex("""[A-Za-z0-9+/_-]{16,}={0,2}""")

    suspend fun resolve(inputUrl: String, maxHops: Int = 15): ResolveResult = withContext(Dispatchers.IO) {
        val cleaned = normalizeUrl(inputUrl)
        val hops = mutableListOf<String>()
        var current = cleaned
        var note = "HTTP + Meta/JS + Multi-decode"
        var needsWeb = false

        // Vòng 1: bóc tham số / base64 nhiều lớp
        current = unwrapRecursive(current, hops)

        // Vòng 2: theo dõi 30x + kiểm tra body HTML (meta refresh / JS redirect / base64)
        for (step in 0 until maxHops) {
            if (!hops.contains(current)) hops.add(current)
            val snap = fetchOnce(current) ?: break

            val nextFromHeader = snap.location
            if (nextFromHeader != null && nextFromHeader != current) {
                current = unwrapRecursive(nextFromHeader, hops)
                note = "Followed HTTP redirect chain"
                continue
            }

            val body = snap.body
            if (body != null) {
                val extracted = extractFromHtml(current, body)
                if (extracted != null && extracted != current) {
                    current = unwrapRecursive(extracted, hops)
                    note = "Extracted from HTML/JS/Base64"
                    continue
                }
                if (looksLikeChallenge(body)) {
                    needsWeb = true
                    note = "JS challenge/countdown -> mở Web Bypass"
                }
            }
            break
        }

        if (!hops.contains(current)) hops.add(current)
        ResolveResult(
            finalUrl = current,
            hops = hops,
            note = note,
            needsWebBypass = needsWeb || (hops.size <= 1 && current == cleaned)
        )
    }

    private data class HttpSnapshot(val status: Int, val location: String?, val body: String?)

    private fun fetchOnce(urlStr: String): HttpSnapshot? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 9000
                readTimeout = 9000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8")
            }
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")?.let { URL(url, it).toString() }
            val body = if (code in 200..299 || code in 300..399) {
                val stream = try { conn.inputStream } catch (_: Exception) { conn.errorStream }
                stream?.use { s ->
                    BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).use { br ->
                        val sb = StringBuilder()
                        var line: String?
                        var readBytes = 0
                        while (br.readLine().also { line = it } != null && readBytes < 262144) {
                            sb.append(line).append('\n')
                            readBytes += (line?.length ?: 0)
                        }
                        sb.toString()
                    }
                }
            } else null
            HttpSnapshot(code, loc, body)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun unwrapRecursive(startUrl: String, hops: MutableList<String>, depth: Int = 5): String {
        var cur = normalizeUrl(startUrl)
        for (i in 0 until depth) {
            val next = extractEmbeddedUrl(cur) ?: break
            if (next == cur) break
            if (!hops.contains(cur)) hops.add(cur)
            cur = normalizeUrl(next)
        }
        return cur
    }

    private fun extractFromHtml(baseUrl: String, html: String): String? {
        metaRefreshRegex.find(html)?.groupValues?.getOrNull(1)?.let { raw ->
            val cleaned = raw.trim().trim('\'', '"')
            if (cleaned.isNotEmpty()) return resolveRelative(baseUrl, cleaned)
        }
        for (rx in jsRedirectRegexes) {
            rx.find(html)?.groupValues?.getOrNull(1)?.let { raw ->
                if (raw.startsWith("http", true) || raw.startsWith("/")) {
                    return resolveRelative(baseUrl, raw)
                }
            }
        }
        for (m in base64BlobRegex.findAll(html)) {
            val decoded = tryDecodeBase64(m.value)
            if (decoded != null && (decoded.startsWith("http://", true) || decoded.startsWith("https://", true))) {
                return decoded
            }
        }
        return null
    }

    private fun looksLikeChallenge(html: String): Boolean {
        val lower = html.lowercase()
        return lower.contains("cf-browser-verification") ||
            lower.contains("turnstile") ||
            lower.contains("recaptcha") ||
            lower.contains("countdown") ||
            lower.contains("please wait") ||
            lower.contains("verify you are human")
    }

    private fun extractEmbeddedUrl(urlStr: String): String? {
        return try {
            val uri = Uri.parse(urlStr)
            for (key in paramKeys) {
                val raw = uri.getQueryParameter(key) ?: continue
                val dec = Uri.decode(raw)
                if (dec.startsWith("http://", true) || dec.startsWith("https://", true)) return dec
                tryDecodeBase64(dec)?.let { if (it.startsWith("http", true)) return it }
            }
            val frag = uri.fragment
            if (!frag.isNullOrBlank()) {
                tryDecodeBase64(frag)?.let { if (it.startsWith("http", true)) return it }
            }
            val lastSeg = uri.lastPathSegment ?: return null
            tryDecodeBase64(lastSeg)?.let { if (it.startsWith("http", true)) return it }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun tryDecodeBase64(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.length < 12) return null
        val norm = trimmed.replace('-', '+').replace('_', '/')
        val pad = (4 - norm.length % 4) % 4
        val padded = norm + "=".repeat(pad)
        return try {
            val bytes = Base64.decode(padded, Base64.DEFAULT)
            val text = String(bytes, StandardCharsets.UTF_8).trim()
            if (text.startsWith("http://", true) || text.startsWith("https://", true)) text else null
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveRelative(base: String, target: String): String {
        return try { URL(URL(base), target).toString() } catch (_: Exception) { target }
    }

    fun normalizeUrl(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return t
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }
}
