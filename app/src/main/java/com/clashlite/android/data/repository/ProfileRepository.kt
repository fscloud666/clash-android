package com.clashlite.android.data.repository

import android.content.Context
import com.clashlite.android.data.model.ProfileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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
            val request = Request.Builder()
                .url(url.trim())
                .header("User-Agent", "clash-verge/v2.0.0 mihomo/1.19")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("下载订阅失败: HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    error("订阅返回内容为空")
                }

                val userInfo = parseSubscriptionUserInfo(response.header("Subscription-Userinfo"))
                val id = UUID.randomUUID().toString()
                val fileName = "$id.yaml"
                File(profilesDir, fileName).writeText(body)

                val resolvedName = name.trim().ifEmpty {
                    extractFileName(response.header("Content-Disposition")) ?: "订阅配置"
                }

                val item = ProfileItem(
                    id = id,
                    name = resolvedName,
                    url = url.trim(),
                    fileName = fileName,
                    updatedAt = System.currentTimeMillis(),
                    uploadBytes = userInfo.upload,
                    downloadBytes = userInfo.download,
                    totalBytes = userInfo.total,
                    expireTimestamp = userInfo.expire
                )
                val updated = _profiles.value + item
                writeIndex(updated)
                _profiles.value = updated
                item
            }
        }
    }

    suspend fun updateSubscription(profile: ProfileItem): Result<ProfileItem> = withContext(Dispatchers.IO) {
        if (profile.url.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("本地配置无订阅链接"))
        }
        runCatching {
            val request = Request.Builder()
                .url(profile.url)
                .header("User-Agent", "clash-verge/v2.0.0 mihomo/1.19")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("更新失败: HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) error("订阅内容为空")

                getConfigFile(profile).writeText(body)
                val userInfo = parseSubscriptionUserInfo(response.header("Subscription-Userinfo"))
                val updatedItem = profile.copy(
                    updatedAt = System.currentTimeMillis(),
                    uploadBytes = userInfo.upload,
                    downloadBytes = userInfo.download,
                    totalBytes = userInfo.total,
                    expireTimestamp = userInfo.expire
                )
                updateItem(updatedItem)
                updatedItem
            }
        }
    }

    suspend fun importLocalYaml(name: String, yamlContent: String): Result<ProfileItem> = withContext(Dispatchers.IO) {
        runCatching {
            val id = UUID.randomUUID().toString()
            val fileName = "$id.yaml"
            File(profilesDir, fileName).writeText(yamlContent)
            val item = ProfileItem(
                id = id,
                name = name.trim().ifEmpty { "本地配置" },
                url = "",
                fileName = fileName,
                updatedAt = System.currentTimeMillis()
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
