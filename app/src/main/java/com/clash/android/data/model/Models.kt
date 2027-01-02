package com.clash.android.data.model

import kotlinx.serialization.Serializable

enum class ProxyMode(val coreValue: String, val label: String) {
    RULE("rule", "规则"),
    GLOBAL("global", "全局"),
    DIRECT("direct", "直连");

    companion object {
        fun fromCore(value: String): ProxyMode =
            entries.firstOrNull { it.coreValue.equals(value, ignoreCase = true) } ?: RULE
    }
}

enum class PerAppProxyMode(val label: String, val description: String) {
    BYPASS("黑名单模式（绕过选中应用）", "选中的应用直连，其余应用走代理"),
    PROXY("白名单模式（仅代理选中应用）", "仅选中的应用走代理，其余应用直连")
}

enum class AdBlockMode(val coreValue: String, val label: String, val hint: String) {
    OFF("off", "关闭", "未开启"),
    LIGHT("light", "轻度", "秋风规则 · 低误杀"),
    STRONG("strong", "增强", "秋风 + 全量规则")
}

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
}

enum class VpnState {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING
}

@Serializable
data class ProfileItem(
    val id: String,
    val name: String,
    val url: String = "",
    val fileName: String,
    val updatedAt: Long = System.currentTimeMillis(),
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireTimestamp: Long = 0L,
    val nodeCount: Int = 0
)

@Serializable
data class ProxyGroup(
    val name: String,
    val type: String,
    val now: String = "",
    val all: List<String> = emptyList(),
    val delays: Map<String, Int> = emptyMap()
)

@Serializable
data class LeafNode(
    val name: String,
    val type: String = "",
    val delay: Int = 0,
    val selected: Boolean = false
)

@Serializable
data class TrafficStats(
    val up: Long = 0L,
    val down: Long = 0L,
    val upTotal: Long = 0L,
    val downTotal: Long = 0L
)

@Serializable
data class DiagResult(
    val domain: String = "",
    val reachable: Boolean = false,
    val delayMs: Int = 0,
    val rule: String = "",
    val policy: String = "",
    val node: String = "",
    val error: String = ""
)

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean
)

data class AppSettings(
    val proxyMode: ProxyMode = ProxyMode.RULE,
    val adBlockMode: AdBlockMode = AdBlockMode.OFF,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val perAppEnabled: Boolean = false,
    val perAppMode: PerAppProxyMode = PerAppProxyMode.BYPASS,
    val selectedPackages: Set<String> = emptySet(),
    val hideSystemApps: Boolean = true,
    val ipv6Enabled: Boolean = false,
    val bypassPrivateNetworks: Boolean = true,
    val autoStartOnBoot: Boolean = false,
    val allowLan: Boolean = false,
    val lanPort: Int = 7890,
    val lanUsername: String = "",
    val lanPassword: String = "",
    val activeProfileId: String? = null
)
