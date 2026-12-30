package com.clashlite.android.core

import com.clashlite.android.data.model.ProxyGroup
import com.clashlite.android.data.model.TrafficStats
import kotlinx.serialization.json.Json

/**
 * Reflection-based bridge to the gomobile-compiled mihomo core (`com.clashlite.core.Core`).
 *
 * Why reflection?
 * 1. Allows Android Studio to sync & compile the app even before running `scripts/build-core.sh`.
 * 2. Automatically activates full mihomo functionality the moment `app/libs/clash-core.aar` is present.
 */
object MihomoBridge {

    private const val CORE_CLASS = "com.clashlite.core.Core"

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val coreClass: Class<*>? by lazy {
        runCatching { Class.forName(CORE_CLASS) }.getOrNull()
    }

    val isCoreAvailable: Boolean
        get() = coreClass != null

    fun coreVersion(): String {
        val cls = coreClass ?: return "未编译内核（请运行 build-core.sh 或使用 GitHub Actions）"
        return runCatching {
            cls.getMethod("coreVersion").invoke(null) as? String ?: "mihomo"
        }.getOrElse { "mihomo (unknown)" }
    }

    fun start(homeDir: String, configPath: String, tunFd: Int): Result<Unit> {
        val cls = coreClass ?: return Result.failure(
            IllegalStateException("mihomo 内核未打包（app/libs/clash-core.aar 缺失），请先执行 scripts/build-core.sh")
        )
        return runCatching {
            cls.getMethod("start", String::class.java, String::class.java, Int::class.javaPrimitiveType)
                .invoke(null, homeDir, configPath, tunFd)
            Unit
        }
    }

    fun stop(): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return runCatching {
            cls.getMethod("stop").invoke(null)
            Unit
        }
    }

    fun isRunning(): Boolean {
        val cls = coreClass ?: return false
        return runCatching {
            cls.getMethod("isRunning").invoke(null) as? Boolean ?: false
        }.getOrDefault(false)
    }

    fun setMode(mode: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return runCatching {
            cls.getMethod("setMode", String::class.java).invoke(null, mode)
            Unit
        }
    }

    fun getProxies(): List<ProxyGroup> {
        val cls = coreClass ?: return emptyList()
        return runCatching {
            val raw = cls.getMethod("getProxiesJSON").invoke(null) as? String ?: "[]"
            json.decodeFromString<List<ProxyGroup>>(raw)
        }.getOrDefault(emptyList())
    }

    fun selectProxy(groupName: String, proxyName: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return runCatching {
            cls.getMethod("selectProxy", String::class.java, String::class.java)
                .invoke(null, groupName, proxyName)
            Unit
        }
    }

    fun urlTest(
        groupName: String,
        testUrl: String = "https://www.gstatic.com/generate_204",
        timeoutMs: Int = 5000
    ): Result<Map<String, Int>> {
        val cls = coreClass ?: return Result.success(emptyMap())
        return runCatching {
            val raw = cls.getMethod(
                "urlTest",
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(null, groupName, testUrl, timeoutMs) as? String ?: "{}"
            json.decodeFromString<Map<String, Int>>(raw)
        }
    }

    fun getTraffic(): TrafficStats {
        val cls = coreClass ?: return TrafficStats()
        return runCatching {
            val raw = cls.getMethod("getTrafficJSON").invoke(null) as? String ?: return TrafficStats()
            json.decodeFromString<TrafficStats>(raw)
        }.getOrDefault(TrafficStats())
    }
}
