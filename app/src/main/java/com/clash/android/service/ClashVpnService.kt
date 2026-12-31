package com.clash.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import com.clash.android.ClashApp
import com.clash.android.MainActivity
import com.clash.android.R
import com.clash.android.core.MihomoBridge
import com.clash.android.data.model.AppSettings
import com.clash.android.data.model.PerAppProxyMode
import com.clash.android.data.model.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

class ClashVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.clash.android.action.START"
        const val ACTION_STOP = "com.clash.android.action.STOP"

        private const val CHANNEL_ID = "clash_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TUN_MTU = 9000
        private const val TUN_ADDRESS_V4 = "172.19.0.1"
        private const val TUN_ADDRESS_V6 = "fdfe:dcba:9876::1"
        private const val TUN_DNS_V4 = "172.19.0.2"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var statsJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            // Handle manual start, system Always-On VPN (SERVICE_INTERFACE), and sticky restart (null)
            ACTION_START, SERVICE_INTERFACE, null -> startTunnel()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startTunnel() {
        if (VpnController.vpnState.value == VpnState.RUNNING ||
            VpnController.vpnState.value == VpnState.STARTING
        ) {
            return
        }

        VpnController.clearError()
        VpnController.updateState(VpnState.STARTING)
        requestTileUpdate()

        startForegroundCompat(buildNotification("正在连接..."))

        serviceScope.launch {
            try {
                val app = application as ClashApp
                val settings = app.settingsRepository.getSnapshot()
                val profiles = app.profileRepository.profiles.value
                val activeProfile = profiles.firstOrNull { it.id == settings.activeProfileId }
                    ?: profiles.firstOrNull()

                if (activeProfile == null) {
                    failAndStop("请先导入并选择一个 Clash 配置文件")
                    return@launch
                }

                val configFile = app.profileRepository.getConfigFile(activeProfile)
                if (!configFile.exists()) {
                    failAndStop("配置文件不存在：${activeProfile.name}")
                    return@launch
                }

                // 1. Register VpnService.protect(fd) hook and LAN sharing flag
                MihomoBridge.setSocketProtector { fd -> protect(fd) }
                MihomoBridge.setAllowLan(settings.allowLan || settings.rootGatewayShare)

                // 2. Build TUN interface with Karing-style Per-App Proxy rules
                val tun = buildTunInterface(settings)
                if (tun == null) {
                    failAndStop("无法建立系统 VPN TUN 接口，请检查 VPN 权限")
                    return@launch
                }
                tunInterface = tun

                // 3. Start mihomo Go core attached to a dedicated duplicated TUN fd
                val homeDir = File(filesDir, "mihomo").apply { mkdirs() }
                ensureGeoDatabase(homeDir)
                val coreTunFd = ParcelFileDescriptor.dup(tun.fileDescriptor).detachFd()
                val startResult = MihomoBridge.start(homeDir.absolutePath, configFile.absolutePath, coreTunFd)
                if (startResult.isFailure) {
                    failAndStop(startResult.exceptionOrNull()?.message ?: "mihomo 内核启动失败")
                    return@launch
                }

                MihomoBridge.setMode(settings.proxyMode.coreValue)
                VpnController.updateState(VpnState.RUNNING)
                VpnController.updateProxyGroups(MihomoBridge.getProxies())
                requestTileUpdate()
                updateNotification("已连接 · ${activeProfile.name} (${settings.proxyMode.label})")

                // 4. Enable Root transparent hotspot & Wi-Fi gateway sharing if toggled on
                if (settings.rootGatewayShare) {
                    val shareRes = RootShareManager.enableRootGatewayShare()
                    if (shareRes.isFailure) {
                        VpnController.reportError("Root 网络共享开启失败：${shareRes.exceptionOrNull()?.message}")
                    }
                }

                startTrafficPolling()
            } catch (e: Exception) {
                failAndStop("启动异常：${e.message}")
            }
        }
    }

    private fun buildTunInterface(settings: AppSettings): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("Clash")
            .setMtu(TUN_MTU)
            .addAddress(TUN_ADDRESS_V4, 30)
            .addDnsServer(TUN_DNS_V4)
            .setBlocking(false)

        builder.addRoute("0.0.0.0", 0)

        if (settings.ipv6Enabled) {
            builder.addAddress(TUN_ADDRESS_V6, 126)
            builder.addRoute("::", 0)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Apply Karing-style Per-App Proxy rules
        applyPerAppProxyRules(builder, settings)

        return builder.establish()
    }

    private fun applyPerAppProxyRules(builder: Builder, settings: AppSettings) {
        val selfPkg = packageName
        if (!settings.perAppEnabled) {
            runCatching { builder.addDisallowedApplication(selfPkg) }
            return
        }

        when (settings.perAppMode) {
            PerAppProxyMode.BYPASS -> {
                // Blacklist mode: bypass selected apps + always bypass self
                (settings.selectedPackages + selfPkg).forEach { pkg ->
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
            PerAppProxyMode.PROXY -> {
                // Whitelist mode: only proxy selected apps (never self)
                val allowed = settings.selectedPackages.filter { it != selfPkg }
                if (allowed.isEmpty()) {
                    // Fallback to excluding self so VPN doesn't drop all traffic unintentionally
                    runCatching { builder.addDisallowedApplication(selfPkg) }
                } else {
                    allowed.forEach { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
            }
        }
    }

    private fun ensureGeoDatabase(homeDir: File) {
        val geoFiles = listOf("Country.mmdb", "ASN.mmdb", "geoip.dat", "geosite.dat")
        for (name in geoFiles) {
            val target = File(homeDir, name)
            if (target.exists() && target.length() > 1024L) continue
            runCatching {
                assets.open(name).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun startTrafficPolling() {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            while (isActive && VpnController.vpnState.value == VpnState.RUNNING) {
                VpnController.updateTraffic(MihomoBridge.getTraffic())
                delay(1000L)
            }
        }
    }

    private fun failAndStop(reason: String) {
        VpnController.reportError(reason)
        stopTunnel()
    }

    private fun stopTunnel() {
        statsJob?.cancel()
        statsJob = null

        if (VpnController.vpnState.value != VpnState.STOPPED) {
            VpnController.updateState(VpnState.STOPPING)
        }

        runCatching {
            serviceScope.launch { RootShareManager.disableRootGatewayShare() }
        }
        runCatching { MihomoBridge.stop() }
        runCatching { MihomoBridge.setSocketProtector(null) }
        runCatching { tunInterface?.close() }
        tunInterface = null

        VpnController.updateState(VpnState.STOPPED)
        requestTileUpdate()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun requestTileUpdate() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, ClashTileService::class.java)
            )
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Clash 代理服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持代理隧道在后台稳定运行"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ClashVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_shield)
            .setContentTitle("Clash")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "断开", stopIntent)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
