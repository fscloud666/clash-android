package com.clash.android.core

import com.clash.android.data.model.DiagResult
import com.clash.android.data.model.LeafNode
import com.clash.android.data.model.ProxyGroup
import com.clash.android.data.model.TrafficStats
import kotlinx.serialization.json.Json
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Reflection-based bridge to the gomobile-compiled mihomo core (`com.clash.core.Core`).
 *
 * Why reflection?
 * 1. Allows Android Studio to sync & compile the app even before running `scripts/build-core.sh`.
 * 2. Automatically activates full mihomo functionality the moment `app/libs/clash-core.aar` is present.
 */
object MihomoBridge {

    private const val CORE_CLASS = "com.clash.core.Core"
    private const val PROTECTOR_INTERFACE = "com.clash.core.SocketProtector"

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

    private inline fun <T> invokeCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: InvocationTargetException) {
        Result.failure(e.targetException ?: e)
    } catch (e: Throwable) {
        Result.failure(e)
    }

    fun setSocketProtector(protectFn: ((Int) -> Boolean)?): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            val iface = Class.forName(PROTECTOR_INTERFACE)
            val method = cls.getMethod("setSocketProtector", iface)
            if (protectFn == null) {
                method.invoke(null, null)
            } else {
                val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, m, args ->
                    if (m.name == "protect" && args != null && args.isNotEmpty()) {
                        protectFn((args[0] as Number).toInt())
                    } else {
                        false
                    }
                }
                method.invoke(null, proxy)
            }
            Unit
        }
    }

    fun setAdBlockMode(mode: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod("setAdBlockMode", String::class.java).invoke(null, mode)
            Unit
        }
    }

    fun setAllowLan(enabled: Boolean): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod("setAllowLan", Boolean::class.javaPrimitiveType).invoke(null, enabled)
            Unit
        }
    }

    fun setLanAuth(port: Int, username: String, password: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod(
                "setLanAuth",
                Int::class.javaPrimitiveType,
                String::class.java,
                String::class.java
            ).invoke(null, port, username, password)
            Unit
        }
    }

    fun warmUp(homeDir: String, configPath: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod("warmUp", String::class.java, String::class.java)
                .invoke(null, homeDir, configPath)
            Unit
        }
    }

    fun diagnoseDomain(domain: String, timeoutMs: Int = 4000): DiagResult {
        val cls = coreClass ?: return DiagResult(domain = domain, error = "内核未就绪")
        return runCatching {
            val raw = cls.getMethod(
                "diagnoseDomainJSON",
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(null, domain, timeoutMs) as? String ?: return DiagResult(domain = domain, error = "检测无返回")
            json.decodeFromString<DiagResult>(raw)
        }.getOrElse { DiagResult(domain = domain, error = it.message ?: "检测失败") }
    }

    fun start(homeDir: String, configPath: String, tunFd: Int): Result<Unit> {
        val cls = coreClass ?: return Result.failure(
            IllegalStateException("mihomo 内核未打包（app/libs/clash-core.aar 缺失），请先执行 scripts/build-core.sh")
        )
        return invokeCatching {
            cls.getMethod("start", String::class.java, String::class.java, Int::class.javaPrimitiveType)
                .invoke(null, homeDir, configPath, tunFd)
            Unit
        }
    }

    fun notifyNetworkChanged(): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod("notifyNetworkChanged").invoke(null)
            Unit
        }
    }

    fun stop(): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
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

    fun getAllNodes(): List<LeafNode> {
        val cls = coreClass ?: return emptyList()
        return runCatching {
            val raw = cls.getMethod("getAllNodesJSON").invoke(null) as? String ?: "[]"
            json.decodeFromString<List<LeafNode>>(raw)
        }.getOrDefault(emptyList())
    }

    fun selectMainNode(nodeName: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod("selectMainNode", String::class.java)
                .invoke(null, nodeName)
            Unit
        }
    }

    fun selectProxy(groupName: String, proxyName: String): Result<Unit> {
        val cls = coreClass ?: return Result.success(Unit)
        return invokeCatching {
            cls.getMethod("selectProxy", String::class.java, String::class.java)
                .invoke(null, groupName, proxyName)
            Unit
        }
    }

    fun urlTest(
        groupName: String,
        testUrl: String = "http://cp.cloudflare.com/generate_204",
        timeoutMs: Int = 5000
    ): Result<Map<String, Int>> {
        val cls = coreClass ?: return Result.success(emptyMap())
        return invokeCatching {
            val raw = cls.getMethod(
                "urlTest",
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(null, groupName, testUrl, timeoutMs) as? String ?: "{}"
            json.decodeFromString<Map<String, Int>>(raw)
        }
    }

    fun urlTestAll(
        testUrl: String = "http://cp.cloudflare.com/generate_204",
        timeoutMs: Int = 5000
    ): Result<Map<String, Int>> {
        val cls = coreClass ?: return Result.success(emptyMap())
        return invokeCatching {
            val raw = cls.getMethod(
                "urlTestAll",
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(null, testUrl, timeoutMs) as? String ?: "{}"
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
