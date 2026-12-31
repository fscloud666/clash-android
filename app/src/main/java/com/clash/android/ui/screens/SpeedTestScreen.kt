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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

private data class SpeedtestServer(
    val uploadUrl: String,
    val baseUrl: String,
    val city: String,
    val country: String,
    val sponsor: String
)

/**
 * Unified 4-thread Ookla Speedtest (speedtest.net) bandwidth & latency screen.
 * Automatically picks the closest global Speedtest server to the active proxy exit IP.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedTestScreen(
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val json = remember { Json { ignoreUnknownKeys = true } }
    var testJob by remember { mutableStateOf<Job?>(null) }

    var isRunning by remember { mutableStateOf(false) }
    var stageText by remember { mutableStateOf("点击下方按钮开始 Speedtest 测速") }
    var progress by remember { mutableFloatStateOf(0f) }
    var downloadMbps by remember { mutableFloatStateOf(0f) }
    var uploadMbps by remember { mutableFloatStateOf(0f) }
    var pingMs by remember { mutableIntStateOf(0) }
    var jitterMs by remember { mutableIntStateOf(0) }
    var serverInfo by remember { mutableStateOf("--") }
    var errorText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { testJob?.cancel() }
    }

    fun startTest() {
        testJob?.cancel()
        errorText = null
        isRunning = true
        progress = 0.04f
        downloadMbps = 0f
        uploadMbps = 0f
        pingMs = 0
        jitterMs = 0
        serverInfo = "匹配最近测速机房..."

        testJob = scope.launch {
            val client = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .build()

            try {
                // Phase 1: Discover closest Ookla Speedtest servers to current exit IP
                stageText = "正在匹配最近的 Speedtest 机房..."
                val servers = withContext(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url("https://www.speedtest.net/api/js/servers?engine=js&limit=5")
                        .header("User-Agent", "Mozilla/5.0")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("获取测速服务器失败: HTTP ${resp.code}")
                        val body = resp.body?.string().orEmpty()
                        json.parseToJsonElement(body).jsonArray.mapNotNull { elem ->
                            val obj = elem.jsonObject
                            val uploadUrl = obj["url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                            val baseUrl = uploadUrl.substringBeforeLast("/")
                            SpeedtestServer(
                                uploadUrl = uploadUrl,
                                baseUrl = baseUrl,
                                city = obj["name"]?.jsonPrimitive?.content.orEmpty(),
                                country = obj["country"]?.jsonPrimitive?.content.orEmpty(),
                                sponsor = obj["sponsor"]?.jsonPrimitive?.content.orEmpty()
                            )
                        }
                    }
                }
                if (servers.isEmpty()) error("未找到可用的 Speedtest 测速节点")
                progress = 0.14f

                // Phase 2: Pick fastest server & measure Ping / Jitter
                stageText = "正在测量延迟与抖动..."
                var bestServer = servers.first()
                var bestPings = emptyList<Long>()
                var bestAvg = Long.MAX_VALUE

                withContext(Dispatchers.IO) {
                    for (srv in servers.take(3)) {
                        val probes = mutableListOf<Long>()
                        repeat(3) {
                            runCatching {
                                val t0 = System.nanoTime()
                                val req = Request.Builder()
                                    .url("${srv.baseUrl}/latency.txt?r=${System.nanoTime()}")
                                    .build()
                                client.newCall(req).execute().use { r ->
                                    if (r.isSuccessful) {
                                        r.body?.string()
                                        probes.add((System.nanoTime() - t0) / 1_000_000L)
                                    }
                                }
                            }
                        }
                        if (probes.isNotEmpty()) {
                            val avg = probes.average().toLong()
                            if (avg < bestAvg) {
                                bestAvg = avg
                                bestServer = srv
                                bestPings = probes
                            }
                        }
                    }
                }

                if (bestPings.isEmpty()) error("测速节点无响应，请检查网络连接")
                pingMs = bestPings.average().toInt()
                jitterMs = if (bestPings.size >= 2) {
                    bestPings.zipWithNext { a, b -> abs(a - b) }.average().toInt()
                } else 0
                serverInfo = listOf(bestServer.city, bestServer.sponsor)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                progress = 0.25f

                // Phase 3: 4-thread parallel Download for 6 seconds
                stageText = "正在 4 线程并发下载测速..."
                val dlBytes = AtomicLong(0L)
                val dlStartNs = System.nanoTime()
                val dlDurationMs = 6000L
                val dlUrl = "${bestServer.baseUrl}/random4000x4000.jpg"

                coroutineScope {
                    val workers = List(4) {
                        launch(Dispatchers.IO) {
                            val buf = ByteArray(32 * 1024)
                            while (isActive && (System.nanoTime() - dlStartNs) / 1_000_000L < dlDurationMs) {
                                runCatching {
                                    val req = Request.Builder()
                                        .url("$dlUrl?r=${System.nanoTime()}")
                                        .build()
                                    client.newCall(req).execute().use { resp ->
                                        val stream = resp.body?.byteStream() ?: return@use
                                        while (isActive && (System.nanoTime() - dlStartNs) / 1_000_000L < dlDurationMs) {
                                            val n = stream.read(buf)
                                            if (n <= 0) break
                                            dlBytes.addAndGet(n.toLong())
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val ticker = launch {
                        while (isActive) {
                            val elapsedMs = (System.nanoTime() - dlStartNs) / 1_000_000L
                            val sec = (elapsedMs / 1000.0).coerceAtLeast(0.1)
                            downloadMbps = ((dlBytes.get() * 8.0) / 1_000_000.0 / sec).toFloat()
                            progress = 0.25f + 0.40f * (elapsedMs.toFloat() / dlDurationMs.toFloat()).coerceIn(0f, 1f)
                            if (elapsedMs >= dlDurationMs) break
                            delay(150L)
                        }
                    }
                    ticker.join()
                    workers.forEach { it.cancel() }
                }

                // Phase 4: 4-thread parallel Upload for 5 seconds
                stageText = "正在 4 线程并发上传测速..."
                val ulBytes = AtomicLong(0L)
                val ulStartNs = System.nanoTime()
                val ulDurationMs = 5000L
                val chunk = ByteArray(512 * 1024) { 0x41 }
                val mediaType = "application/octet-stream".toMediaType()

                coroutineScope {
                    val workers = List(4) {
                        launch(Dispatchers.IO) {
                            while (isActive && (System.nanoTime() - ulStartNs) / 1_000_000L < ulDurationMs) {
                                runCatching {
                                    val req = Request.Builder()
                                        .url(bestServer.uploadUrl)
                                        .post(chunk.toRequestBody(mediaType))
                                        .build()
                                    client.newCall(req).execute().use { resp ->
                                        if (resp.isSuccessful) {
                                            ulBytes.addAndGet(chunk.size.toLong())
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val ticker = launch {
                        while (isActive) {
                            val elapsedMs = (System.nanoTime() - ulStartNs) / 1_000_000L
                            val sec = (elapsedMs / 1000.0).coerceAtLeast(0.1)
                            uploadMbps = ((ulBytes.get() * 8.0) / 1_000_000.0 / sec).toFloat()
                            progress = 0.65f + 0.35f * (elapsedMs.toFloat() / ulDurationMs.toFloat()).coerceIn(0f, 1f)
                            if (elapsedMs >= ulDurationMs) break
                            delay(150L)
                        }
                    }
                    ticker.join()
                    workers.forEach { it.cancel() }
                }

                progress = 1f
                stageText = "Speedtest 测速完成"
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
                title = { Text("Speedtest 测速") },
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

            // Matched Speedtest Server Card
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
                        text = "测速机房",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = serverInfo,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
