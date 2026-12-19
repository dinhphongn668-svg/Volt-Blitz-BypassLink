package com.ritmada.linkbypass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        } else {
            ""
        }

        setContent {
            MaterialTheme {
                BypassScreen(initialUrl = sharedText)
            }
        }
    }
}

@Composable
private fun BypassScreen(initialUrl: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var inputUrl by remember { mutableStateOf(initialUrl) }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ResolveResult?>(null) }
    var showWebBypass by remember { mutableStateOf(false) }

    if (showWebBypass) {
        WebBypassPanel(
            startUrl = inputUrl,
            onCapturedUrl = { captured ->
                val prevHops = result?.hops.orEmpty()
                val updatedHops = (prevHops + LinkResolver.normalizeUrl(inputUrl) + captured).distinct()
                result = ResolveResult(
                    finalUrl = captured,
                    hops = updatedHops,
                    note = "Captured via WebView hook"
                )
                showWebBypass = false
            },
            onClose = { showWebBypass = false }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Link Bypass Resolver v1.1", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = inputUrl,
            onValueChange = { inputUrl = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Dán link rút gọn / redirect") },
            singleLine = true
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !loading && inputUrl.isNotBlank(),
                onClick = {
                    loading = true
                    scope.launch {
                        result = LinkResolver.resolve(inputUrl)
                        loading = false
                    }
                }
            ) {
                Text(if (loading) "Đang xử lý..." : "Bypass")
            }

            OutlinedButton(
                enabled = inputUrl.isNotBlank(),
                onClick = { showWebBypass = true }
            ) {
                Text("Web Hook")
            }

            OutlinedButton(
                enabled = inputUrl.isNotBlank() || result != null,
                onClick = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (!clip.isNullOrBlank()) inputUrl = clip
                }
            ) {
                Text("Dán")
            }
        }

        result?.let { res ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("url", res.finalUrl))
                    }
                ) {
                    Text("Copy đích")
                }
                OutlinedButton(
                    onClick = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.finalUrl)))
                    }
                ) {
                    Text("Mở đích")
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Đích cuối:", style = MaterialTheme.typography.labelMedium)
                    Text(res.finalUrl, fontFamily = FontFamily.Monospace)
                    Text("Chế độ: ${res.note}", style = MaterialTheme.typography.bodySmall)
                }
            }

            Text("Chuỗi chuyển hướng (${res.hops.size}):", style = MaterialTheme.typography.titleSmall)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(res.hops) { idx, hop ->
                    Text("${idx + 1}. $hop", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
