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
import com.clash.android.data.model.AppSettings
import com.clash.android.data.model.VpnState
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
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

private data class SpeedEndpoint(
    val pingUrl: String,
    val downloadUrl: String,
    val uploadUrl: String,
    val label: String
)

private const val CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

/**
 * Unified 4-thread parallel Speedtest screen:
 * Tries Ookla Speedtest.net closest server first; if the proxy exit IP gets WAF 403/429,
 * seamlessly falls back to 4-thread Cloudflare Edge so testing never fails with HTTP 403.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedTestScreen(
    vpnState: VpnState,
    settings: AppSettings,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val json = remember { Json { ignoreUnknownKeys = true } }
    var testJob by remember { mutableStateOf<Job?>(null) }

    var isRunning by remember { mutableStateOf(false) }
    var stageText by remember { mutableStateOf("点击下方按钮开始 4 线程测速") }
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
        serverInfo = "匹配最近测速节点..."

        testJob = scope.launch {
            val clientBuilder = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)

            // Route Speedtest through Clash's local loopback mixed-port when VPN is active
            // (since Clash app itself is excluded from Android VpnService to prevent routing loops)
            if (vpnState == VpnState.RUNNING) {
                clientBuilder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", settings.lanPort)))
                if (settings.allowLan && settings.lanUsername.isNotBlank()) {
                    val cred = Credentials.basic(settings.lanUsername, settings.lanPassword)
                    clientBuilder.proxyAuthenticator { _, response ->
                        response.request.newBuilder().header("Proxy-Authorization", cred).build()
                    }
                }
            }
            val client = clientBuilder.build()

            try {
                // Phase 1: Try Ookla Speedtest closest server, seamlessly fall back to Cloudflare Edge on 403
                stageText = "正在匹配最近测速机房..."
                val endpoint = withContext(Dispatchers.IO) {
                    discoverOoklaEndpoint(client, json) ?: discoverCloudflareEndpoint(client)
                }
                serverInfo = endpoint.label
                progress = 0.16f

                // Phase 2: Measure Ping & Jitter (4 probes)
                stageText = "正在测量延迟与抖动..."
                val pings = mutableListOf<Long>()
                withContext(Dispatchers.IO) {
                    repeat(4) {
                        runCatching {
                            val sep = if ("?" in endpoint.pingUrl) "&" else "?"
                            val t0 = System.nanoTime()
                            val req = Request.Builder()
                                .url("${endpoint.pingUrl}${sep}r=${System.nanoTime()}")
                                .header("User-Agent", CHROME_UA)
                                .build()
                            client.newCall(req).execute().use { r ->
                                if (r.isSuccessful) {
                                    r.body?.string()
                                    pings.add((System.nanoTime() - t0) / 1_000_000L)
                                }
                            }
                        }
                    }
                }
                if (pings.isEmpty()) error("测速节点无响应，请检查网络连接")
                pingMs = pings.average().toInt()
                jitterMs = if (pings.size >= 2) {
                    pings.zipWithNext { a, b -> abs(a - b) }.average().toInt()
                } else 0
                progress = 0.25f

                // Phase 3: 4-thread parallel Download (6 seconds)
                stageText = "正在 4 线程并发下载测速..."
                val dlBytes = AtomicLong(0L)
                val dlStartNs = System.nanoTime()
                val dlDurationMs = 6000L

                coroutineScope {
                    val workers = List(4) {
                        launch(Dispatchers.IO) {
                            val buf = ByteArray(32 * 1024)
                            while (isActive && (System.nanoTime() - dlStartNs) / 1_000_000L < dlDurationMs) {
                                runCatching {
                                    val sep = if ("?" in endpoint.downloadUrl) "&" else "?"
                                    val req = Request.Builder()
                                        .url("${endpoint.downloadUrl}${sep}r=${System.nanoTime()}")
                                        .header("User-Agent", CHROME_UA)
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

                // Phase 4: 4-thread parallel Upload (5 seconds)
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
                                        .url(endpoint.uploadUrl)
                                        .header("User-Agent", CHROME_UA)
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
                stageText = "测速完成"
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
                title = { Text("网络测速") },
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

private fun discoverOoklaEndpoint(client: OkHttpClient, json: Json): SpeedEndpoint? {
    return runCatching {
        val req = Request.Builder()
            .url("https://www.speedtest.net/api/js/servers?engine=js&limit=3")
            .header("User-Agent", CHROME_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", "https://www.speedtest.net/")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val body = resp.body?.string().orEmpty()
            val arr = json.parseToJsonElement(body).jsonArray
            val first = arr.firstOrNull()?.jsonObject ?: return@runCatching null
            val uploadUrl = first["url"]?.jsonPrimitive?.content ?: return@runCatching null
            val baseUrl = uploadUrl.substringBeforeLast("/")
            val city = first["name"]?.jsonPrimitive?.content.orEmpty()
            val sponsor = first["sponsor"]?.jsonPrimitive?.content.orEmpty()
            val label = listOf(city, sponsor).filter { it.isNotBlank() }.joinToString(" · ")
                .ifBlank { "Speedtest" }
            SpeedEndpoint(
                pingUrl = "$baseUrl/latency.txt",
                downloadUrl = "$baseUrl/random4000x4000.jpg",
                uploadUrl = uploadUrl,
                label = label
            )
        }
    }.getOrNull()
}

private fun discoverCloudflareEndpoint(client: OkHttpClient): SpeedEndpoint {
    var label = "Cloudflare Edge"
    runCatching {
        val req = Request.Builder()
            .url("https://speed.cloudflare.com/cdn-cgi/trace")
            .header("User-Agent", CHROME_UA)
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) {
                val map = resp.body?.string().orEmpty().lines().mapNotNull { line ->
                    val kv = line.split("=", limit = 2)
                    if (kv.size == 2) kv[0] to kv[1] else null
                }.toMap()
                val loc = map["loc"].orEmpty()
                val colo = map["colo"].orEmpty()
                if (loc.isNotBlank() || colo.isNotBlank()) {
                    label = "CF · " + listOf(loc, colo).filter { it.isNotBlank() }.joinToString(" / ")
                }
            }
        }
    }
    return SpeedEndpoint(
        pingUrl = "https://speed.cloudflare.com/cdn-cgi/trace",
        downloadUrl = "https://speed.cloudflare.com/__down?bytes=20000000",
        uploadUrl = "https://speed.cloudflare.com/__up",
        label = label
    )
}
