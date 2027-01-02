package com.clash.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

class ClashVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.clash.android.action.START"
        const val ACTION_STOP = "com.clash.android.action.STOP"

        const val CHANNEL_ID = "clash_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TUN_MTU = 1500
        private const val TUN_ADDRESS_V4 = "172.19.0.1"
        private const val TUN_ADDRESS_V6 = "fdfe:dcba:9876::1"
        private const val TUN_DNS_V4 = "172.19.0.2"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var startJob: Job? = null
    private var statsJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val availableNetworks = mutableSetOf<Network>()
    @Volatile
    private var lastUnderlyingNetwork: Network? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnelAsync()
            // Handle manual start, system Always-On VPN (SERVICE_INTERFACE), and sticky restart (null)
            ACTION_START, SERVICE_INTERFACE, null -> startTunnel()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopTunnelAsync()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnelSync()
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

        startJob?.cancel()
        startJob = serviceScope.launch {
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

                // 1. Register VpnService.protect(fd) BEFORE warming up so any socket created during
                //    config parse/DNS init is already protected against TUN loops.
                MihomoBridge.setSocketProtector { fd -> protect(fd) }

                val homeDir = File(filesDir, "mihomo").apply { mkdirs() }
                app.preloadGeoDatabases()
                MihomoBridge.setAllowLan(settings.allowLan)
                MihomoBridge.setLanAuth(settings.lanPort, settings.lanUsername, settings.lanPassword)
                MihomoBridge.setAdBlockMode(settings.adBlockMode.coreValue)
                val warmResult = MihomoBridge.warmUp(homeDir.absolutePath, configFile.absolutePath)
                if (warmResult.isFailure) {
                    failAndStop(warmResult.exceptionOrNull()?.message ?: "mihomo 配置解析失败")
                    return@launch
                }

                // 2. Establish TUN interface
                val tun = buildTunInterface(settings)
                if (tun == null) {
                    failAndStop("无法建立系统 VPN TUN 接口，请检查 VPN 权限")
                    return@launch
                }
                tunInterface = tun

                // 3. Attach TUN fd to the already-warm mihomo core (Hot-Core fast path: ~20ms)
                val coreTunFd = ParcelFileDescriptor.dup(tun.fileDescriptor).detachFd()
                val startResult = MihomoBridge.start(homeDir.absolutePath, configFile.absolutePath, coreTunFd)
                if (startResult.isFailure) {
                    failAndStop(startResult.exceptionOrNull()?.message ?: "mihomo TUN 启动失败")
                    return@launch
                }

                MihomoBridge.setMode(settings.proxyMode.coreValue)
                // Update UI state immediately without waiting for proxy list serialization
                VpnController.updateState(VpnState.RUNNING)
                requestTileUpdate()
                updateNotification("已连接 · ${activeProfile.name}")

                // Refresh proxy groups & flat node list asynchronously for instant start feel
                serviceScope.launch {
                    VpnController.updateProxyGroups(MihomoBridge.getProxies())
                    VpnController.updateAllNodes(MihomoBridge.getAllNodes())
                }

                registerNetworkCallback()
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

    private fun pickBestNetwork(cm: ConnectivityManager): Network? {
        synchronized(availableNetworks) {
            if (availableNetworks.isEmpty()) return null
            return availableNetworks.maxByOrNull { net ->
                val caps = cm.getNetworkCapabilities(net)
                when {
                    caps == null -> 0
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 30
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 20
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 10
                    else -> 5
                } + if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) 1 else 0
            }
        }
    }

    private fun updateUnderlyingNetwork(cm: ConnectivityManager) {
        val best = pickBestNetwork(cm)
        val prev = lastUnderlyingNetwork
        if (best == prev) return
        lastUnderlyingNetwork = best
        runCatching {
            setUnderlyingNetworks(if (best != null) arrayOf(best) else null)
        }
        if (prev != null && best != null) {
            serviceScope.launch {
                MihomoBridge.notifyNetworkChanged()
            }
        }
    }

    private fun registerNetworkCallback() {
        unregisterNetworkCallback()
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(availableNetworks) { availableNetworks.add(network) }
                updateUnderlyingNetwork(cm)
            }

            override fun onLost(network: Network) {
                synchronized(availableNetworks) { availableNetworks.remove(network) }
                updateUnderlyingNetwork(cm)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                synchronized(availableNetworks) { availableNetworks.add(network) }
                updateUnderlyingNetwork(cm)
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(request, cb) }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        synchronized(availableNetworks) { availableNetworks.clear() }
        lastUnderlyingNetwork = null
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun startTrafficPolling() {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            // Only poll traffic stats while the app UI is visible in foreground (zero wakeups when screen is off)
            VpnController.isUiForeground.collectLatest { isForeground ->
                if (!isForeground) return@collectLatest
                while (isActive && VpnController.vpnState.value == VpnState.RUNNING) {
                    VpnController.updateTraffic(MihomoBridge.getTraffic())
                    delay(1000L)
                }
            }
        }
    }

    private fun failAndStop(reason: String) {
        VpnController.reportError(reason)
        stopTunnelSync()
    }

    private fun stopTunnelAsync() {
        startJob?.cancel()
        startJob = null
        serviceScope.launch {
            stopTunnelSync()
        }
    }

    private fun stopTunnelSync() {
        unregisterNetworkCallback()
        statsJob?.cancel()
        statsJob = null

        if (VpnController.vpnState.value != VpnState.STOPPED) {
            VpnController.updateState(VpnState.STOPPING)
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
                "Clash 后台服务",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "保持代理在后台运行（可在此关闭以完全隐藏通知栏提示）"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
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

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_shield)
            .setContentTitle("Clash")
            .setContentText(statusText)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(openAppIntent)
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
