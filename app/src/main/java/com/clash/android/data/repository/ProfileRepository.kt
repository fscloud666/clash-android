package com.clash.android.data.repository

import android.content.Context
import com.clash.android.ClashApp
import com.clash.android.data.model.ProfileItem
import com.clash.android.data.model.VpnState
import com.clash.android.data.parser.NodeUriParser
import com.clash.android.service.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit

class ProfileRepository(private val context: Context) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val profilesDir: File
        get() = File(context.filesDir, "profiles").apply { mkdirs() }

    private val indexFile: File
        get() = File(profilesDir, "index.json")

    private val _profiles = MutableStateFlow<List<ProfileItem>>(emptyList())
    val profiles: StateFlow<List<ProfileItem>> = _profiles.asStateFlow()

    init {
        _profiles.value = readIndex()
    }

    fun getConfigFile(profile: ProfileItem): File = File(profilesDir, profile.fileName)

    suspend fun readConfigContent(profile: ProfileItem): String = withContext(Dispatchers.IO) {
        val file = getConfigFile(profile)
        if (file.exists()) file.readText() else ""
    }

    suspend fun saveConfigContent(profile: ProfileItem, yamlContent: String) = withContext(Dispatchers.IO) {
        getConfigFile(profile).writeText(yamlContent)
        updateItem(profile.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun importFromUrl(name: String, url: String): Result<ProfileItem> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim()

            // If user pasted single/multi node URI(s) instead of an HTTP subscription URL, parse directly!
            if (NodeUriParser.looksLikeNodeUris(trimmed) ||
                (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true))
            ) {
                val parsed = NodeUriParser.normalizeToClashYaml(trimmed).getOrThrow()
                val id = UUID.randomUUID().toString()
                val fileName = "$id.yaml"
                File(profilesDir, fileName).writeText(parsed.yaml)
                val item = ProfileItem(
                    id = id,
                    name = name.trim().ifEmpty { "导入节点 (${parsed.nodeCount})" },
                    url = "",
                    fileName = fileName,
                    updatedAt = System.currentTimeMillis(),
                    nodeCount = parsed.nodeCount
                )
                val updated = _profiles.value + item
                writeIndex(updated)
                _profiles.value = updated
                return@runCatching item
            }

            val fetchResult = fetchSubscriptionWithFallbackUA(trimmed)
            val parsed = NodeUriParser.normalizeToClashYaml(fetchResult.body).getOrThrow()
            val userInfo = parseSubscriptionUserInfo(fetchResult.userInfoHeader)
            val id = UUID.randomUUID().toString()
            val fileName = "$id.yaml"
            File(profilesDir, fileName).writeText(parsed.yaml)

            val resolvedName = name.trim().ifEmpty {
                extractFileName(fetchResult.contentDisposition) ?: "订阅配置"
            }

            val item = ProfileItem(
                id = id,
                name = resolvedName,
                url = trimmed,
                fileName = fileName,
                updatedAt = System.currentTimeMillis(),
                uploadBytes = userInfo.upload,
                downloadBytes = userInfo.download,
                totalBytes = userInfo.total,
                expireTimestamp = userInfo.expire,
                nodeCount = parsed.nodeCount
            )
            val updated = _profiles.value + item
            writeIndex(updated)
            _profiles.value = updated
            item
        }
    }

    suspend fun updateSubscription(profile: ProfileItem): Result<ProfileItem> = withContext(Dispatchers.IO) {
        if (profile.url.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("本地/单节点配置无远程订阅链接"))
        }
        runCatching {
            val fetchResult = fetchSubscriptionWithFallbackUA(profile.url)
            val parsed = NodeUriParser.normalizeToClashYaml(fetchResult.body).getOrThrow()
            getConfigFile(profile).writeText(parsed.yaml)
            val userInfo = parseSubscriptionUserInfo(fetchResult.userInfoHeader)
            val updatedItem = profile.copy(
                updatedAt = System.currentTimeMillis(),
                uploadBytes = userInfo.upload,
                downloadBytes = userInfo.download,
                totalBytes = userInfo.total,
                expireTimestamp = userInfo.expire,
                nodeCount = parsed.nodeCount
            )
            updateItem(updatedItem)
            updatedItem
        }
    }

    private data class FetchResult(
        val body: String,
        val userInfoHeader: String?,
        val contentDisposition: String?
    )

    private suspend fun fetchSubscriptionWithFallbackUA(url: String): FetchResult {
        val clients = mutableListOf(httpClient)
        // If VPN is running, also allow fallback through Clash's local loopback mixed-port
        if (VpnController.vpnState.value == VpnState.RUNNING) {
            val app = context.applicationContext as? ClashApp
            val settings = app?.settingsRepository?.getSnapshot()
            val port = settings?.lanPort ?: 7890
            val proxyClientBuilder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
            if (settings != null && settings.allowLan && settings.lanUsername.isNotBlank()) {
                val cred = Credentials.basic(settings.lanUsername, settings.lanPassword)
                proxyClientBuilder.proxyAuthenticator { _, response ->
                    response.request.newBuilder().header("Proxy-Authorization", cred).build()
                }
            }
            clients.add(proxyClientBuilder.build())
        }

        val userAgents = listOf(
            "clash.meta",
            "ClashMetaForAndroid/2.11.0",
            "ClashforWindows/0.20.39"
        )
        var lastError = "下载订阅失败"
        for (client in clients) {
            for (ua in userAgents) {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", ua)
                    .build()
                try {
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            lastError = "下载订阅失败: HTTP ${response.code}"
                            return@use
                        }
                        val body = response.body?.string().orEmpty()
                        if (body.isBlank()) {
                            lastError = "订阅返回内容为空"
                            return@use
                        }
                        if (NodeUriParser.normalizeToClashYaml(body).isSuccess) {
                            return FetchResult(
                                body = body,
                                userInfoHeader = response.header("Subscription-Userinfo"),
                                contentDisposition = response.header("Content-Disposition")
                            )
                        } else {
                            lastError = "订阅返回内容无法解析为 Clash 配置或节点列表"
                        }
                    }
                } catch (e: Exception) {
                    lastError = "网络请求失败: ${e.message}"
                }
            }
        }
        error(lastError)
    }

    suspend fun importLocalYaml(name: String, yamlContent: String): Result<ProfileItem> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = NodeUriParser.normalizeToClashYaml(yamlContent).getOrThrow()
            val id = UUID.randomUUID().toString()
            val fileName = "$id.yaml"
            File(profilesDir, fileName).writeText(parsed.yaml)
            val item = ProfileItem(
                id = id,
                name = name.trim().ifEmpty { "本地配置" },
                url = "",
                fileName = fileName,
                updatedAt = System.currentTimeMillis(),
                nodeCount = parsed.nodeCount
            )
            val updated = _profiles.value + item
            writeIndex(updated)
            _profiles.value = updated
            item
        }
    }

    suspend fun deleteProfile(profile: ProfileItem) = withContext(Dispatchers.IO) {
        getConfigFile(profile).delete()
        val updated = _profiles.value.filterNot { it.id == profile.id }
        writeIndex(updated)
        _profiles.value = updated
    }

    private fun updateItem(item: ProfileItem) {
        val updated = _profiles.value.map { if (it.id == item.id) item else it }
        writeIndex(updated)
        _profiles.value = updated
    }

    private fun readIndex(): List<ProfileItem> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ProfileItem>>(indexFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(list: List<ProfileItem>) {
        indexFile.writeText(json.encodeToString(list))
    }

    private data class SubUserInfo(
        val upload: Long = 0L,
        val download: Long = 0L,
        val total: Long = 0L,
        val expire: Long = 0L
    )

    private fun parseSubscriptionUserInfo(header: String?): SubUserInfo {
        if (header.isNullOrBlank()) return SubUserInfo()
        val map = header.split(";").mapNotNull { part ->
            val kv = part.trim().split("=", limit = 2)
            if (kv.size == 2) kv[0].trim().lowercase() to (kv[1].trim().toLongOrNull() ?: 0L)
            else null
        }.toMap()
        return SubUserInfo(
            upload = map["upload"] ?: 0L,
            download = map["download"] ?: 0L,
            total = map["total"] ?: 0L,
            expire = map["expire"] ?: 0L
        )
    }

    private fun extractFileName(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        val match = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?").find(disposition)
        return match?.groupValues?.getOrNull(1)?.removeSuffix(".yaml")?.removeSuffix(".yml")
    }
}
