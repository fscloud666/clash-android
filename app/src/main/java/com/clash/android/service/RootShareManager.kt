package com.clash.android.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Root-powered transparent Hotspot & Same-Wi-Fi Gateway sharing into Clash's VpnService TUN.
 *
 * Uses dedicated iptables chains (CLASH_FWD / CLASH_NAT / CLASH_MANGLE) and ip rule pref 5000-5001 / table 2024
 * so teardown is 100% clean and leaves zero residual rules on the system.
 */
object RootShareManager {

    data class LocalAddressInfo(
        val ifaceName: String,
        val ip: String
    )

    fun getLocalIpv4Addresses(): List<LocalAddressInfo> {
        val result = mutableListOf<LocalAddressInfo>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name
                if (name.startsWith("tun") || name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) {
                    continue
                }
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        result.add(LocalAddressInfo(name, addr.hostAddress ?: continue))
                    }
                }
            }
        }
        return result.sortedBy { it.ifaceName }
    }

    suspend fun checkRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        val res = runSuCommand("id")
        res.isSuccess && (res.getOrNull()?.contains("uid=0") == true)
    }

    suspend fun enableRootGatewayShare(): Result<String> = withContext(Dispatchers.IO) {
        val script = """
            set -e
            TUN_IF=$(ip -o link show | grep -oE 'tun[0-9]+' | head -n 1)
            if [ -z "${'$'}TUN_IF" ]; then
              echo "未检测到 VPN TUN 网卡，请先启动代理" >&2
              exit 1
            fi

            # 1. Enable IPv4 forwarding
            sysctl -w net.ipv4.ip_forward=1 >/dev/null 2>&1 || echo 1 > /proc/sys/net/ipv4/ip_forward

            # 2. Clean any previous Clash rules first (idempotent)
            ip rule del pref 5000 2>/dev/null || true
            ip rule del pref 5001 2>/dev/null || true
            ip route flush table 2024 2>/dev/null || true

            # 3. Route table 2024 -> tun0
            ip route replace default dev "${'$'}TUN_IF" table 2024

            # 4. Forward & NAT chains
            iptables -N CLASH_FWD 2>/dev/null || iptables -F CLASH_FWD
            iptables -D FORWARD -j CLASH_FWD 2>/dev/null || true
            iptables -I FORWARD 1 -j CLASH_FWD
            iptables -A CLASH_FWD -o "${'$'}TUN_IF" -j ACCEPT
            iptables -A CLASH_FWD -i "${'$'}TUN_IF" -m state --state RELATED,ESTABLISHED -j ACCEPT

            iptables -t nat -N CLASH_NAT_POST 2>/dev/null || iptables -t nat -F CLASH_NAT_POST
            iptables -t nat -D POSTROUTING -j CLASH_NAT_POST 2>/dev/null || true
            iptables -t nat -I POSTROUTING 1 -j CLASH_NAT_POST
            iptables -t nat -A CLASH_NAT_POST -o "${'$'}TUN_IF" -j MASQUERADE

            # 5. DNS hijack for hotspot & gateway clients pointing DNS to this phone
            iptables -t nat -N CLASH_NAT_PRE 2>/dev/null || iptables -t nat -F CLASH_NAT_PRE
            iptables -t nat -D PREROUTING -j CLASH_NAT_PRE 2>/dev/null || true
            iptables -t nat -I PREROUTING 1 -j CLASH_NAT_PRE

            # 6. Mark forwarded packets from Hotspot (ap+/swlan+/wlan1/wlan2/rndis+) and Same-Wi-Fi Gateway (wlan0)
            iptables -t mangle -N CLASH_MANGLE 2>/dev/null || iptables -t mangle -F CLASH_MANGLE
            iptables -t mangle -D PREROUTING -j CLASH_MANGLE 2>/dev/null || true
            iptables -t mangle -I PREROUTING 1 -j CLASH_MANGLE

            # Bypass local/private/broadcast destinations (except DNS port 53 which mihomo hijacks)
            for IFACE in ap+ swlan+ softap+ rndis+ wlan1 wlan2 wlan0; do
              iptables -t nat -A CLASH_NAT_PRE -i "${'$'}IFACE" -p udp --dport 53 -j DNAT --to-destination 172.19.0.2:53 2>/dev/null || true
              iptables -t nat -A CLASH_NAT_PRE -i "${'$'}IFACE" -p tcp --dport 53 -j DNAT --to-destination 172.19.0.2:53 2>/dev/null || true
            done

            # Return early for local/private traffic so LAN devices and phone self-access stay intact
            iptables -t mangle -A CLASH_MANGLE -p udp --dport 53 -j MARK --set-mark 0x2024
            iptables -t mangle -A CLASH_MANGLE -p tcp --dport 53 -j MARK --set-mark 0x2024
            iptables -t mangle -A CLASH_MANGLE -d 127.0.0.0/8 -j RETURN
            iptables -t mangle -A CLASH_MANGLE -d 10.0.0.0/8 -j RETURN
            iptables -t mangle -A CLASH_MANGLE -d 172.16.0.0/12 -j RETURN
            iptables -t mangle -A CLASH_MANGLE -d 192.168.0.0/16 -j RETURN
            iptables -t mangle -A CLASH_MANGLE -d 224.0.0.0/4 -j RETURN
            iptables -t mangle -A CLASH_MANGLE -d 255.255.255.255/32 -j RETURN

            for IFACE in ap+ swlan+ softap+ rndis+ wlan1 wlan2 wlan0; do
              iptables -t mangle -A CLASH_MANGLE -i "${'$'}IFACE" -j MARK --set-mark 0x2024 2>/dev/null || true
            done

            # 7. Policy rule: marked packets -> table 2024 (tun0)
            ip rule add fwmark 0x2024 lookup 2024 pref 5000
            echo "已启用 Root 热点与网关透明共享 (${'$'}TUN_IF)"
        """.trimIndent()

        runSuCommand(script)
    }

    suspend fun disableRootGatewayShare(): Result<String> = withContext(Dispatchers.IO) {
        val script = """
            ip rule del pref 5000 2>/dev/null || true
            ip rule del pref 5001 2>/dev/null || true
            ip route flush table 2024 2>/dev/null || true

            iptables -D FORWARD -j CLASH_FWD 2>/dev/null || true
            iptables -F CLASH_FWD 2>/dev/null || true
            iptables -X CLASH_FWD 2>/dev/null || true

            iptables -t nat -D POSTROUTING -j CLASH_NAT_POST 2>/dev/null || true
            iptables -t nat -F CLASH_NAT_POST 2>/dev/null || true
            iptables -t nat -X CLASH_NAT_POST 2>/dev/null || true

            iptables -t nat -D PREROUTING -j CLASH_NAT_PRE 2>/dev/null || true
            iptables -t nat -F CLASH_NAT_PRE 2>/dev/null || true
            iptables -t nat -X CLASH_NAT_PRE 2>/dev/null || true

            iptables -t mangle -D PREROUTING -j CLASH_MANGLE 2>/dev/null || true
            iptables -t mangle -F CLASH_MANGLE 2>/dev/null || true
            iptables -t mangle -X CLASH_MANGLE 2>/dev/null || true
            echo "已清理 Root 共享规则"
        """.trimIndent()

        runSuCommand(script)
    }

    private fun runSuCommand(script: String): Result<String> = runCatching {
        val proc = ProcessBuilder("su", "-c", script)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().use { it.readText() }.trim()
        val code = proc.waitFor()
        if (code != 0) {
            error(output.ifBlank { "Root 命令执行失败 (exit=$code)，请确认已授予 Magisk/KernelSU Root 权限" })
        }
        output
    }
}
