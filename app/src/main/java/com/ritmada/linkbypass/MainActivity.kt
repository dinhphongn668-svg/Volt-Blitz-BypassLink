package com.ritmada.linkbypass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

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

@Composable
private fun LinkBypassScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var inputUrl by remember { mutableStateOf("") }
    var resultUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Sẵn sàng") }
    var isLoading by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("LinkBypass", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = inputUrl,
            onValueChange = { inputUrl = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Dán link rút gọn / redirect") }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !isLoading && inputUrl.isNotBlank(),
                onClick = {
                    val raw = inputUrl.trim()
                    isLoading = true
                    statusText = "Đang bypass..."
                    scope.launch {
                        val (finalUrl, message) = resolveRedirects(raw)
                        resultUrl = finalUrl
                        statusText = message
                        isLoading = false
                    }
                }
            ) {
                Text(if (isLoading) "Đang chạy..." else "Bypass")
            }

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
                Text("Mở")
            }
        }

        Text("Trạng thái: $statusText")
        if (resultUrl.isNotBlank()) {
            Text(resultUrl, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private suspend fun resolveRedirects(initialInput: String): Pair<String, String> =
    withContext(Dispatchers.IO) {
        try {
            var currentUrl = if (initialInput.startsWith("http://") || initialInput.startsWith("https://")) {
                initialInput
            } else {
                "https://$initialInput"
            }

            repeat(10) {
                val url = URL(currentUrl)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                try {
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val location = conn.getHeaderField("Location") ?: return@withContext currentUrl to "Dừng ở HTTP $code"
                        currentUrl = URI(currentUrl).resolve(location).toString()
                    } else {
                        return@withContext currentUrl to "Xong (HTTP $code)"
                    }
                } finally {
                    conn.disconnect()
                }
            }
            currentUrl to "Đạt giới hạn 10 bước redirect"
        } catch (e: Exception) {
            "" to (e.message ?: "Lỗi kết nối")
        }
    }
    
