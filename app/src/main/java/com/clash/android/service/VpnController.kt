package com.clash.android.service

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.clash.android.core.MihomoBridge
import com.clash.android.data.model.LeafNode
import com.clash.android.data.model.ProxyGroup
import com.clash.android.data.model.ProxyMode
import com.clash.android.data.model.TrafficStats
import com.clash.android.data.model.VpnState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Central state holder bridging UI, ClashVpnService, and ClashTileService.
 */
object VpnController {

    private val _vpnState = MutableStateFlow(VpnState.STOPPED)
    val vpnState: StateFlow<VpnState> = _vpnState.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficStats())
    val traffic: StateFlow<TrafficStats> = _traffic.asStateFlow()

    private val _proxyGroups = MutableStateFlow<List<ProxyGroup>>(emptyList())
    val proxyGroups: StateFlow<List<ProxyGroup>> = _proxyGroups.asStateFlow()

    private val _allNodes = MutableStateFlow<List<LeafNode>>(emptyList())
    val allNodes: StateFlow<List<LeafNode>> = _allNodes.asStateFlow()

    private val _connectedSinceMs = MutableStateFlow(0L)
    val connectedSinceMs: StateFlow<Long> = _connectedSinceMs.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _isUiForeground = MutableStateFlow(false)
    val isUiForeground: StateFlow<Boolean> = _isUiForeground.asStateFlow()

    fun setUiForeground(foreground: Boolean) {
        _isUiForeground.value = foreground
    }

    internal fun updateState(state: VpnState) {
        _vpnState.value = state
        when (state) {
            VpnState.RUNNING -> {
                if (_connectedSinceMs.value == 0L) {
                    _connectedSinceMs.value = System.currentTimeMillis()
                }
            }
            VpnState.STOPPED -> {
                _connectedSinceMs.value = 0L
                _traffic.value = TrafficStats()
            }
            else -> Unit
        }
    }

    internal fun updateTraffic(stats: TrafficStats) {
        _traffic.value = stats
    }

    internal fun updateProxyGroups(groups: List<ProxyGroup>) {
        _proxyGroups.value = groups
    }

    internal fun updateAllNodes(nodes: List<LeafNode>) {
        _allNodes.value = nodes
    }

    internal fun reportError(message: String?) {
        _lastError.value = message
    }

    fun clearError() {
        _lastError.value = null
    }

    fun startVpn(context: Context) {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            val helper = Intent(context, VpnPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(helper)
            return
        }
        val intent = Intent(context, ClashVpnService::class.java).apply {
            action = ClashVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopVpn(context: Context) {
        val intent = Intent(context, ClashVpnService::class.java).apply {
            action = ClashVpnService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun toggleVpn(context: Context) {
        when (_vpnState.value) {
            VpnState.RUNNING, VpnState.STARTING -> stopVpn(context)
            VpnState.STOPPED, VpnState.STOPPING -> startVpn(context)
        }
    }

    fun switchMode(mode: ProxyMode) {
        if (_vpnState.value == VpnState.RUNNING) {
            MihomoBridge.setMode(mode.coreValue)
        }
    }

    fun refreshProxies() {
        val groups = MihomoBridge.getProxies()
        val nodes = MihomoBridge.getAllNodes()
        if (groups.isNotEmpty() || _vpnState.value == VpnState.RUNNING) {
            _proxyGroups.value = groups
        }
        if (nodes.isNotEmpty() || _vpnState.value == VpnState.RUNNING) {
            _allNodes.value = nodes
        }
    }

    fun selectMainNode(nodeName: String): Result<Unit> {
        val res = MihomoBridge.selectMainNode(nodeName)
        if (res.isSuccess) {
            refreshProxies()
        }
        return res
    }

    fun selectProxy(groupName: String, proxyName: String): Result<Unit> {
        val res = MihomoBridge.selectProxy(groupName, proxyName)
        if (res.isSuccess) {
            refreshProxies()
        }
        return res
    }
}
