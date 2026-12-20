package com.ritmada.linkbypass

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

data class BypassOutcome(
    val finalUrl: String = "",
    val status: String = "Sẵn sàng",
    val needsChallengeWebView: Boolean = false,
    val startUrlForWebView: String = ""
)

fun normalizeUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
}

fun extractEmbeddedTarget(urlStr: String): String? {
    val uri = runCatching { Uri.parse(urlStr) }.getOrNull() ?: return null
    val keys = listOf(
        "url", "target", "redirect", "redirect_url", "r", "u",
        "dest", "destination", "link", "to", "go", "next", "continue", "return", "data"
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

fun isChallengeOrGateUrl(urlStr: String): Boolean {
    val lower = urlStr.lowercase()
    val markers = listOf(
        "recaptcha", "hcaptcha", "turnstile", "challenges.cloudflare.com",
        "cdn-cgi/challenge", "aws-waf", "captcha", "verify", "checkpoint", "cf_chl"
    )
    return markers.any { lower.contains(it) }
}

fun tryCaptureDestination(currentUrl: String, originUrl: String): String? {
    if (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://")) return null
    extractEmbeddedTarget(currentUrl)?.let { return it }
    if (isChallengeOrGateUrl(currentUrl)) return null

    val curHost = runCatching { Uri.parse(currentUrl).host.orEmpty() }.getOrDefault("")
    val origHost = runCatching { Uri.parse(originUrl).host.orEmpty() }.getOrDefault("")
    if (curHost.isNotBlank() && origHost.isNotBlank() && curHost != origHost) return currentUrl
    return null
}

suspend fun bypassAuto(initialUrl: String): BypassOutcome = withContext(Dispatchers.IO) {
    extractEmbeddedTarget(initialUrl)?.let { embedded ->
        return@withContext BypassOutcome(finalUrl = embedded, status = "Bóc trực tiếp từ tham số link")
    }

    var current = initialUrl
    var lastBody = ""
    var outcome: BypassOutcome? = null

    try {
        var step = 0
        while (step < 12 && outcome == null) {
            step++
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", MOBILE_UA)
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
                    outcome = BypassOutcome(
                        finalUrl = current,
                        status = "Dừng ở HTTP $code -> mở WebView",
                        needsChallengeWebView = true,
                        startUrlForWebView = current
                    )
                } else {
                    current = runCatching { URI(current).resolve(locationHeader).toString() }.getOrDefault(current)
                    extractEmbeddedTarget(current)?.let { embedded ->
                        outcome = BypassOutcome(finalUrl = embedded, status = "Bóc đích sau redirect")
                    }
                }
            } else {
                lastBody = bodyText
                outcome = inspectHtmlOrChallenge(current, lastBody)
            }
        }

        outcome ?: inspectHtmlOrChallenge(current, lastBody)
    } catch (_: Exception) {
        BypassOutcome(
            status = "HTTP bị chặn/timeout -> mở WebView",
            needsChallengeWebView = true,
            startUrlForWebView = current
        )
    }
}

private fun inspectHtmlOrChallenge(currentUrl: String, html: String): BypassOutcome {
    val lower = html.lowercase()
    val hasCaptcha = isChallengeOrGateUrl(currentUrl) ||
        lower.contains("g-recaptcha") || lower.contains("h-captcha") ||
        lower.contains("cf-turnstile") || lower.contains("challenge-platform") ||
        lower.contains("captcha")

    if (hasCaptcha) {
        return BypassOutcome(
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
        return BypassOutcome(finalUrl = normalizeUrl(metaMatch.groupValues[1]), status = "Bóc từ meta refresh")
    }

    val jsMatch = Regex(
        """(?:window\.location(?:\.href)?|location\.replace)\s*=?\s*['"](https?://[^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    ).find(html)
    if (jsMatch != null) {
        return BypassOutcome(finalUrl = jsMatch.groupValues[1], status = "Bóc từ JS redirect")
    }

    return BypassOutcome(finalUrl = currentUrl, status = "Không có redirect tự động (bấm Captcha UI)")
}
