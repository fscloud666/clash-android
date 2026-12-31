package com.clash.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedTestScreen(
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var testJob by remember { mutableStateOf<Job?>(null) }

    var isRunning by remember { mutableStateOf(false) }
    var stageText by remember { mutableStateOf("点击下方按钮开始 Cloudflare 测速") }
    var progress by remember { mutableFloatStateOf(0f) }
    var downloadMbps by remember { mutableFloatStateOf(0f) }
    var uploadMbps by remember { mutableFloatStateOf(0f) }
    var pingMs by remember { mutableIntStateOf(0) }
    var jitterMs by remember { mutableIntStateOf(0) }
    var exitInfo by remember { mutableStateOf("--") }
    var errorText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { testJob?.cancel() }
    }

    fun startTest() {
        testJob?.cancel()
        errorText = null
        isRunning = true
        progress = 0.05f
        downloadMbps = 0f
        uploadMbps = 0f
        pingMs = 0
        jitterMs = 0
        exitInfo = "探测中..."

        testJob = scope.launch {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .build()

            try {
                // Phase 1: Cloudflare Trace + Ping & Jitter (4 probes)
                stageText = "正在检测 Cloudflare 节点与延迟..."
                val pings = mutableListOf<Long>()
                var traceMap = emptyMap<String, String>()
                withContext(Dispatchers.IO) {
                    repeat(4) {
                        val t0 = System.nanoTime()
                        val req = Request.Builder().url("https://speed.cloudflare.com/cdn-cgi/trace").build()
                        client.newCall(req).execute().use { resp ->
                            val body = resp.body?.string().orEmpty()
                            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                            if (resp.isSuccessful) {
                                pings.add(elapsedMs)
                                if (traceMap.isEmpty()) {
                                    traceMap = body.lines().mapNotNull { line ->
                                        val kv = line.split("=", limit = 2)
                                        if (kv.size == 2) kv[0] to kv[1] else null
                                    }.toMap()
                                }
                            }
                        }
                    }
                }
                if (pings.isEmpty()) error("无法连接到 Cloudflare 测速服务器")
                pingMs = pings.average().toInt()
                jitterMs = if (pings.size >= 2) {
                    pings.zipWithNext { a, b -> abs(a - b) }.average().toInt()
                } else 0
                val loc = traceMap["loc"].orEmpty()
                val colo = traceMap["colo"].orEmpty()
                val ip = traceMap["ip"].orEmpty()
                exitInfo = listOf(loc, colo, ip).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "--" }
                progress = 0.25f

                // Phase 2: Download speed (10 MB from Cloudflare __down)
                stageText = "正在测试下载带宽 (Cloudflare 10MB)..."
                val totalDownloadBytes = 10_000_000L
                withContext(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url("https://speed.cloudflare.com/__down?bytes=$totalDownloadBytes")
                        .build()
                    val t0 = System.nanoTime()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("下载测速失败: HTTP ${resp.code}")
                        val stream = resp.body?.byteStream() ?: error("空响应流")
                        val buffer = ByteArray(32 * 1024)
                        var readTotal = 0L
                        while (true) {
                            val n = stream.read(buffer)
                            if (n <= 0) break
                            readTotal += n
                            val sec = ((System.nanoTime() - t0) / 1e9).coerceAtLeast(0.05)
                            val mbps = ((readTotal * 8.0) / 1_000_000.0 / sec).toFloat()
                            val p = 0.25f + 0.45f * (readTotal.toFloat() / totalDownloadBytes.toFloat()).coerceIn(0f, 1f)
                            withContext(Dispatchers.Main) {
                                downloadMbps = mbps
                                progress = p
                            }
                        }
                    }
                }

                // Phase 3: Upload speed (3 MB to Cloudflare __up)
                stageText = "正在测试上传带宽 (Cloudflare 3MB)..."
                progress = 0.78f
                withContext(Dispatchers.IO) {
                    val payload = ByteArray(3_000_000) { 0x41 }
                    val body = payload.toRequestBody("application/octet-stream".toMediaType())
                    val req = Request.Builder()
                        .url("https://speed.cloudflare.com/__up")
                        .post(body)
                        .build()
                    val t0 = System.nanoTime()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("上传测速失败: HTTP ${resp.code}")
                        val sec = ((System.nanoTime() - t0) / 1e9).coerceAtLeast(0.05)
                        val mbps = ((payload.size * 8.0) / 1_000_000.0 / sec).toFloat()
                        withContext(Dispatchers.Main) {
                            uploadMbps = mbps
                        }
                    }
                }

                progress = 1f
                stageText = "Cloudflare 测速完成"
            } catch (e: Exception) {
                errorText = e.message ?: "测速失败，请检查网络连接"
                stageText = "测速中断"
            } finally {
                isRunning = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cloudflare 测速") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Main Download Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "下载带宽",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = String.format(Locale.US, "%.1f Mbps", downloadMbps),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stageText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Upload & Ping Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "上传速度",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = String.format(Locale.US, "%.1f Mbps", uploadMbps),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Card(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "延迟 / 抖动",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (pingMs > 0) "$pingMs ms · $jitterMs ms" else "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Exit Node Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "出口节点",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = exitInfo,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (!errorText.isNullOrBlank()) {
                Text(
                    text = errorText!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.weight(1f))

            Button(
                onClick = { if (isRunning) testJob?.cancel() else startTest() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(if (isRunning) "停止测速" else "开始测速")
            }
        }
    }
}
