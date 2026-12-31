package com.clash.android.data.parser

import android.net.Uri
import android.util.Base64
import com.clash.android.data.model.LeafNode
import com.clash.android.data.model.ProxyGroup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder

/**
 * Converts single/multiple proxy node URIs (vmess, vless, ss, trojan, hysteria2/hy2)
 * or Base64-encoded subscriptions into standard Mihomo / Clash YAML.
 */
object NodeUriParser {

    data class NormalizedResult(
        val yaml: String,
        val nodeCount: Int,
        val convertedFromUri: Boolean,
        val firstNodeName: String? = null
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val supportedSchemes = listOf(
        "vmess://", "vless://", "ss://", "trojan://", "hysteria2://", "hy2://"
    )

    fun looksLikeNodeUris(input: String): Boolean {
        val trimmed = input.trim()
        return supportedSchemes.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    fun normalizeToClashYaml(rawInput: String): Result<NormalizedResult> {
        val text = rawInput.trim().removePrefix("\uFEFF")
        if (text.isBlank()) {
            return Result.failure(IllegalArgumentException("配置内容为空"))
        }

        // 1. Already a Clash / Mihomo YAML configuration?
        if (looksLikeClashYaml(text)) {
            val preview = extractPreviewNodes(text)
            return Result.success(
                NormalizedResult(
                    yaml = text,
                    nodeCount = preview.size,
                    convertedFromUri = false,
                    firstNodeName = preview.firstOrNull()?.name
                )
            )
        }

        // 2. Plain text node URIs or Base64-encoded node URIs?
        val decodedLines = extractUriLines(text)
        if (decodedLines.isEmpty()) {
            return Result.failure(
                IllegalArgumentException("无法识别订阅内容（既不是标准 Clash YAML，也未包含支持的节点链接）")
            )
        }

        val parsedNodes = mutableListOf<Pair<String, String>>()
        val usedNames = mutableSetOf<String>()

        for (line in decodedLines) {
            val parsed = parseSingleUri(line) ?: continue
            var uniqueName = sanitizeName(parsed.first)
            if (uniqueName.isBlank()) uniqueName = "Node"
            var suffix = 2
            val baseName = uniqueName
            while (!usedNames.add(uniqueName)) {
                uniqueName = "$baseName $suffix"
                suffix++
            }
            val yamlBlock = parsed.second.replace("__NAME_PLACEHOLDER__", yamlQuote(uniqueName))
            parsedNodes.add(uniqueName to yamlBlock)
        }

        if (parsedNodes.isEmpty()) {
            return Result.failure(IllegalArgumentException("未解析到有效节点（支持 vmess / vless / ss / trojan / hysteria2）"))
        }

        val fullYaml = buildClashYaml(parsedNodes)
        return Result.success(
            NormalizedResult(
                yaml = fullYaml,
                nodeCount = parsedNodes.size,
                convertedFromUri = true,
                firstNodeName = parsedNodes.firstOrNull()?.first
            )
        )
    }

    private fun looksLikeClashYaml(text: String): Boolean {
        val hasProxiesKey = Regex("(?m)^\\s*(proxies|proxy-providers)\\s*:").containsMatchIn(text)
        val hasOtherClashKey = Regex("(?m)^\\s*(proxy-groups|rules|mixed-port|port)\\s*:").containsMatchIn(text)
        return hasProxiesKey || hasOtherClashKey
    }

    fun extractPreviewNodes(yaml: String): List<LeafNode> {
        val nodes = mutableListOf<LeafNode>()
        val seen = mutableSetOf<String>()
        val lines = yaml.lines()
        var inProxies = false
        var itemIndent = -1
        var currentName: String? = null
        var currentType = ""

        val strictNameRegex = Regex("""(?:^|[\s,{])name\s*:\s*(?:"([^"]+)"|'([^']+)'|([^,}\r\n#]+))""")
        val strictTypeRegex = Regex("""(?:^|[\s,{])type\s*:\s*(?:"([^"]+)"|'([^']+)'|([^,}\r\n#]+))""")

        fun extractMatch(m: MatchResult?): String? {
            if (m == null) return null
            val raw = m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }
            return raw.trim().ifEmpty { null }
        }

        fun flush() {
            val n = currentName
            if (!n.isNullOrBlank() && seen.add(n)) {
                nodes.add(LeafNode(name = n, type = currentType, delay = 0, selected = nodes.isEmpty()))
            }
            currentName = null
            currentType = ""
        }

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = line.indexOfFirst { it != ' ' && it != '\t' }.coerceAtLeast(0)

            // Top-level YAML section header (indent 0)
            if (indent == 0 && trimmed.endsWith(":")) {
                flush()
                inProxies = trimmed == "proxies:"
                itemIndent = -1
                continue
            }
            if (!inProxies) continue

            // Detect top-level proxy list item (`- ...`) at the exact proxies list indent,
            // ignoring deeper nested lists like `alpn: [ - h2 ]`
            if (trimmed.startsWith("-") && (itemIndent == -1 || indent == itemIndent)) {
                flush()
                itemIndent = indent
                val afterDash = trimmed.removePrefix("-").trim()
                currentName = extractMatch(strictNameRegex.find(afterDash))
                currentType = extractMatch(strictTypeRegex.find(afterDash)).orEmpty()
                continue
            }

            // Only read direct child properties of the proxy item (never nested sub-objects)
            if (itemIndent >= 0 && indent > itemIndent) {
                if (currentName == null && trimmed.startsWith("name:")) {
                    currentName = extractMatch(strictNameRegex.find(trimmed))
                } else if (currentType.isEmpty() && trimmed.startsWith("type:")) {
                    currentType = extractMatch(strictTypeRegex.find(trimmed)).orEmpty()
                }
            }
        }
        flush()
        return nodes
    }

    fun extractPreviewProxyGroups(yaml: String): List<ProxyGroup> {
        val nodeNames = extractPreviewNodes(yaml).map { it.name }
        if (nodeNames.isEmpty()) return emptyList()
        return listOf(
            ProxyGroup(
                name = "当前配置节点（${nodeNames.size}）",
                type = "Preview",
                now = nodeNames.first(),
                all = nodeNames
            )
        )
    }

    private fun estimateYamlProxyCount(yaml: String): Int {
        return extractPreviewProxyGroups(yaml).firstOrNull()?.all?.size ?: 0
    }

    private fun extractUriLines(text: String): List<String> {
        val directLines = text.lines().map { it.trim() }.filter { line ->
            supportedSchemes.any { line.startsWith(it, ignoreCase = true) }
        }
        if (directLines.isNotEmpty()) return directLines

        // Try Base64 decoding (standard or URL-safe, with or without padding)
        val compact = text.replace("\\s".toRegex(), "")
        val decoded = decodeBase64Flexible(compact) ?: return emptyList()
        return decoded.lines().map { it.trim() }.filter { line ->
            supportedSchemes.any { line.startsWith(it, ignoreCase = true) }
        }
    }

    private fun parseSingleUri(uriStr: String): Pair<String, String>? {
        val lower = uriStr.lowercase()
        return when {
            lower.startsWith("vmess://") -> parseVmess(uriStr)
            lower.startsWith("vless://") -> parseVless(uriStr)
            lower.startsWith("trojan://") -> parseTrojan(uriStr)
            lower.startsWith("ss://") -> parseShadowsocks(uriStr)
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") -> parseHysteria2(uriStr)
            else -> null
        }
    }

    private fun parseVmess(uriStr: String): Pair<String, String>? {
        val payload = uriStr.substringAfter("://").trim()
        val decoded = decodeBase64Flexible(payload) ?: return null
        val obj = runCatching { json.parseToJsonElement(decoded).jsonObject }.getOrNull() ?: return null

        val server = obj["add"]?.jsonPrimitive?.content ?: return null
        val port = obj["port"]?.jsonPrimitive?.content?.toIntOrNull() ?: return null
        val uuid = obj["id"]?.jsonPrimitive?.content ?: return null
        val aid = obj["aid"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        val name = obj["ps"]?.jsonPrimitive?.content.orEmpty().ifBlank { "$server:$port" }
        val net = obj["net"]?.jsonPrimitive?.content.orEmpty().ifBlank { "tcp" }
        val tls = obj["tls"]?.jsonPrimitive?.content.orEmpty().equals("tls", ignoreCase = true)
        val sni = obj["sni"]?.jsonPrimitive?.content.orEmpty().ifBlank { obj["host"]?.jsonPrimitive?.content.orEmpty() }
        val path = obj["path"]?.jsonPrimitive?.content.orEmpty().ifBlank { "/" }
        val host = obj["host"]?.jsonPrimitive?.content.orEmpty()

        val sb = StringBuilder()
        sb.appendLine("  - name: __NAME_PLACEHOLDER__")
        sb.appendLine("    type: vmess")
        sb.appendLine("    server: ${yamlQuote(server)}")
        sb.appendLine("    port: $port")
        sb.appendLine("    uuid: ${yamlQuote(uuid)}")
        sb.appendLine("    alterId: $aid")
        sb.appendLine("    cipher: auto")
        sb.appendLine("    udp: true")
        if (tls) {
            sb.appendLine("    tls: true")
            sb.appendLine("    skip-cert-verify: true")
            if (sni.isNotBlank()) sb.appendLine("    servername: ${yamlQuote(sni)}")
        }
        if (net == "ws") {
            sb.appendLine("    network: ws")
            sb.appendLine("    ws-opts:")
            sb.appendLine("      path: ${yamlQuote(path)}")
            if (host.isNotBlank()) {
                sb.appendLine("      headers:")
                sb.appendLine("        Host: ${yamlQuote(host)}")
            }
        } else if (net == "grpc") {
            sb.appendLine("    network: grpc")
            sb.appendLine("    grpc-opts:")
            sb.appendLine("      grpc-service-name: ${yamlQuote(path)}")
        }
        return name to sb.toString().trimEnd()
    }

    private fun parseVless(uriStr: String): Pair<String, String>? {
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return null
        val server = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val uuid = uri.userInfo ?: return null
        val name = urlDecode(uri.fragment.orEmpty()).ifBlank { "$server:$port" }

        val security = uri.getQueryParameter("security").orEmpty().lowercase()
        val sni = uri.getQueryParameter("sni").orEmpty()
        val flow = uri.getQueryParameter("flow").orEmpty()
        val fp = uri.getQueryParameter("fp").orEmpty()
        val pbk = uri.getQueryParameter("pbk").orEmpty()
        val sid = uri.getQueryParameter("sid").orEmpty()
        val type = uri.getQueryParameter("type").orEmpty().lowercase().ifBlank { "tcp" }
        val path = uri.getQueryParameter("path").orEmpty().ifBlank { "/" }
        val host = uri.getQueryParameter("host").orEmpty()
        val serviceName = uri.getQueryParameter("serviceName").orEmpty()

        val sb = StringBuilder()
        sb.appendLine("  - name: __NAME_PLACEHOLDER__")
        sb.appendLine("    type: vless")
        sb.appendLine("    server: ${yamlQuote(server)}")
        sb.appendLine("    port: $port")
        sb.appendLine("    uuid: ${yamlQuote(uuid)}")
        sb.appendLine("    udp: true")
        if (flow.isNotBlank()) sb.appendLine("    flow: ${yamlQuote(flow)}")
        if (security == "tls" || security == "reality") {
            sb.appendLine("    tls: true")
            sb.appendLine("    skip-cert-verify: true")
            if (sni.isNotBlank()) sb.appendLine("    servername: ${yamlQuote(sni)}")
            val resolvedFp = fp.ifBlank { if (security == "reality") "chrome" else "" }
            if (resolvedFp.isNotBlank()) sb.appendLine("    client-fingerprint: ${yamlQuote(resolvedFp)}")
            if (security == "reality" && pbk.isNotBlank()) {
                sb.appendLine("    reality-opts:")
                sb.appendLine("      public-key: ${yamlQuote(pbk)}")
                if (sid.isNotBlank()) sb.appendLine("      short-id: ${yamlQuote(sid)}")
            }
        }
        if (type == "ws") {
            sb.appendLine("    network: ws")
            sb.appendLine("    ws-opts:")
            sb.appendLine("      path: ${yamlQuote(path)}")
            if (host.isNotBlank()) {
                sb.appendLine("      headers:")
                sb.appendLine("        Host: ${yamlQuote(host)}")
            }
        } else if (type == "grpc") {
            sb.appendLine("    network: grpc")
            sb.appendLine("    grpc-opts:")
            sb.appendLine("      grpc-service-name: ${yamlQuote(serviceName.ifBlank { path })}")
        }
        return name to sb.toString().trimEnd()
    }

    private fun parseTrojan(uriStr: String): Pair<String, String>? {
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return null
        val server = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val password = urlDecode(uri.userInfo ?: return null)
        val name = urlDecode(uri.fragment.orEmpty()).ifBlank { "$server:$port" }
        val sni = uri.getQueryParameter("sni").orEmpty().ifBlank { uri.getQueryParameter("peer").orEmpty() }
        val type = uri.getQueryParameter("type").orEmpty().lowercase()
        val path = uri.getQueryParameter("path").orEmpty().ifBlank { "/" }
        val host = uri.getQueryParameter("host").orEmpty()

        val sb = StringBuilder()
        sb.appendLine("  - name: __NAME_PLACEHOLDER__")
        sb.appendLine("    type: trojan")
        sb.appendLine("    server: ${yamlQuote(server)}")
        sb.appendLine("    port: $port")
        sb.appendLine("    password: ${yamlQuote(password)}")
        sb.appendLine("    udp: true")
        sb.appendLine("    skip-cert-verify: true")
        if (sni.isNotBlank()) sb.appendLine("    sni: ${yamlQuote(sni)}")
        if (type == "ws") {
            sb.appendLine("    network: ws")
            sb.appendLine("    ws-opts:")
            sb.appendLine("      path: ${yamlQuote(path)}")
            if (host.isNotBlank()) {
                sb.appendLine("      headers:")
                sb.appendLine("        Host: ${yamlQuote(host)}")
            }
        }
        return name to sb.toString().trimEnd()
    }

    private fun parseShadowsocks(uriStr: String): Pair<String, String>? {
        val withoutScheme = uriStr.substringAfter("://")
        val fragment = withoutScheme.substringAfter("#", "")
        val mainPart = withoutScheme.substringBefore("#").substringBefore("?")

        val method: String
        val password: String
        val server: String
        val port: Int

        if (mainPart.contains("@")) {
            val userInfoRaw = mainPart.substringBefore("@")
            val hostPort = mainPart.substringAfter("@")
            val decodedUserInfo = if (userInfoRaw.contains(":")) userInfoRaw
            else decodeBase64Flexible(userInfoRaw) ?: return null
            method = decodedUserInfo.substringBefore(":")
            password = decodedUserInfo.substringAfter(":")
            server = hostPort.substringBeforeLast(":").trim('[', ']')
            port = hostPort.substringAfterLast(":").toIntOrNull() ?: return null
        } else {
            val decoded = decodeBase64Flexible(mainPart) ?: return null
            val userInfo = decoded.substringBefore("@")
            val hostPort = decoded.substringAfter("@", "")
            if (hostPort.isBlank()) return null
            method = userInfo.substringBefore(":")
            password = userInfo.substringAfter(":")
            server = hostPort.substringBeforeLast(":").trim('[', ']')
            port = hostPort.substringAfterLast(":").toIntOrNull() ?: return null
        }

        val name = urlDecode(fragment).ifBlank { "$server:$port" }
        val sb = StringBuilder()
        sb.appendLine("  - name: __NAME_PLACEHOLDER__")
        sb.appendLine("    type: ss")
        sb.appendLine("    server: ${yamlQuote(server)}")
        sb.appendLine("    port: $port")
        sb.appendLine("    cipher: ${yamlQuote(method)}")
        sb.appendLine("    password: ${yamlQuote(password)}")
        sb.appendLine("    udp: true")
        return name to sb.toString().trimEnd()
    }

    private fun parseHysteria2(uriStr: String): Pair<String, String>? {
        val normalized = if (uriStr.lowercase().startsWith("hy2://")) {
            "hysteria2://" + uriStr.substring(6)
        } else uriStr
        val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return null
        val server = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val password = urlDecode(uri.userInfo ?: return null)
        val name = urlDecode(uri.fragment.orEmpty()).ifBlank { "$server:$port" }
        val sni = uri.getQueryParameter("sni").orEmpty()
        val obfs = uri.getQueryParameter("obfs").orEmpty()
        val obfsPassword = uri.getQueryParameter("obfs-password").orEmpty()

        val sb = StringBuilder()
        sb.appendLine("  - name: __NAME_PLACEHOLDER__")
        sb.appendLine("    type: hysteria2")
        sb.appendLine("    server: ${yamlQuote(server)}")
        sb.appendLine("    port: $port")
        sb.appendLine("    password: ${yamlQuote(password)}")
        sb.appendLine("    skip-cert-verify: true")
        if (sni.isNotBlank()) sb.appendLine("    sni: ${yamlQuote(sni)}")
        if (obfs.isNotBlank()) {
            sb.appendLine("    obfs: ${yamlQuote(obfs)}")
            if (obfsPassword.isNotBlank()) sb.appendLine("    obfs-password: ${yamlQuote(obfsPassword)}")
        }
        return name to sb.toString().trimEnd()
    }

    private fun buildClashYaml(nodes: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        sb.appendLine("mixed-port: 7890")
        sb.appendLine("allow-lan: false")
        sb.appendLine("mode: rule")
        sb.appendLine("log-level: warning")
        sb.appendLine("dns:")
        sb.appendLine("  enable: true")
        sb.appendLine("  enhanced-mode: fake-ip")
        sb.appendLine("  fake-ip-range: 198.18.0.1/16")
        sb.appendLine("  default-nameserver:")
        sb.appendLine("    - 223.5.5.5")
        sb.appendLine("    - 119.29.29.29")
        sb.appendLine("  nameserver:")
        sb.appendLine("    - 223.5.5.5")
        sb.appendLine("    - 119.29.29.29")
        sb.appendLine("    - 8.8.8.8")
        sb.appendLine("proxies:")
        for ((_, block) in nodes) {
            sb.appendLine(block)
        }
        sb.appendLine("proxy-groups:")
        sb.appendLine("  - name: \"🚀 节点选择\"")
        sb.appendLine("    type: select")
        sb.appendLine("    proxies:")
        sb.appendLine("      - \"♻️ 自动选择\"")
        sb.appendLine("      - DIRECT")
        for ((name, _) in nodes) {
            sb.appendLine("      - ${yamlQuote(name)}")
        }
        sb.appendLine("  - name: \"♻️ 自动选择\"")
        sb.appendLine("    type: url-test")
        sb.appendLine("    url: http://cp.cloudflare.com/generate_204")
        sb.appendLine("    interval: 300")
        sb.appendLine("    proxies:")
        for ((name, _) in nodes) {
            sb.appendLine("      - ${yamlQuote(name)}")
        }
        sb.appendLine("rules:")
        sb.appendLine("  - GEOSITE,private,DIRECT")
        sb.appendLine("  - GEOIP,LAN,DIRECT,no-resolve")
        sb.appendLine("  - GEOSITE,cn,DIRECT")
        sb.appendLine("  - GEOIP,CN,DIRECT")
        sb.appendLine("  - MATCH,🚀 节点选择")
        return sb.toString()
    }

    private fun decodeBase64Flexible(raw: String): String? {
        val cleaned = raw.trim().replace('-', '+').replace('_', '/')
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        return runCatching {
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun sanitizeName(name: String): String =
        name.replace("\r", "").replace("\n", " ").trim()

    private fun yamlQuote(value: String): String {
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
