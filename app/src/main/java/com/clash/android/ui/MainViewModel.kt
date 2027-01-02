package com.clash.android.ui

import android.app.Application
import android.graphics.drawable.Drawable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.clash.android.ClashApp
import com.clash.android.core.MihomoBridge
import com.clash.android.data.model.AdBlockMode
import com.clash.android.data.model.AppSettings
import com.clash.android.data.model.DiagResult
import com.clash.android.data.model.InstalledAppInfo
import com.clash.android.data.model.LeafNode
import com.clash.android.data.model.PerAppProxyMode
import com.clash.android.data.model.ProfileItem
import com.clash.android.data.model.ProxyGroup
import com.clash.android.data.model.ProxyMode
import com.clash.android.data.model.ThemeMode
import com.clash.android.data.model.TrafficStats
import com.clash.android.data.model.VpnState
import com.clash.android.data.parser.NodeUriParser
import com.clash.android.service.RootShareManager
import com.clash.android.service.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ClashApp
    private val settingsRepo = app.settingsRepository
    private val profileRepo = app.profileRepository
    private val appListRepo = app.appListRepository

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val profiles: StateFlow<List<ProfileItem>> = profileRepo.profiles
    val vpnState: StateFlow<VpnState> = VpnController.vpnState
    val traffic: StateFlow<TrafficStats> = VpnController.traffic
    val proxyGroups: StateFlow<List<ProxyGroup>> = VpnController.proxyGroups
    val allNodes: StateFlow<List<LeafNode>> = VpnController.allNodes
    val connectedSinceMs: StateFlow<Long> = VpnController.connectedSinceMs
    val lastError: StateFlow<String?> = VpnController.lastError

    private val _previewGroups = MutableStateFlow<List<ProxyGroup>>(emptyList())
    val previewGroups: StateFlow<List<ProxyGroup>> = _previewGroups.asStateFlow()

    private val _previewNodes = MutableStateFlow<List<LeafNode>>(emptyList())
    val previewNodes: StateFlow<List<LeafNode>> = _previewNodes.asStateFlow()

    private val _testingGroup = MutableStateFlow<String?>(null)
    val testingGroup: StateFlow<String?> = _testingGroup.asStateFlow()

    private val _isTestingAll = MutableStateFlow(false)
    val isTestingAll: StateFlow<Boolean> = _isTestingAll.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    private val _diagResult = MutableStateFlow<DiagResult?>(null)
    val diagResult: StateFlow<DiagResult?> = _diagResult.asStateFlow()

    private val _isDiagnosing = MutableStateFlow(false)
    val isDiagnosing: StateFlow<Boolean> = _isDiagnosing.asStateFlow()

    fun diagnoseDomain(domain: String) {
        if (_isDiagnosing.value) return
        if (vpnState.value != VpnState.RUNNING) {
            _snackbarMessage.value = "请先启动代理后再进行网络检测"
            return
        }
        _isDiagnosing.value = true
        viewModelScope.launch(Dispatchers.IO) {
            _diagResult.value = MihomoBridge.diagnoseDomain(domain)
            _isDiagnosing.value = false
        }
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun clearError() {
        VpnController.clearError()
    }

    fun toggleVpn() {
        VpnController.toggleVpn(app)
    }

    fun setProxyMode(mode: ProxyMode) {
        viewModelScope.launch {
            settingsRepo.setProxyMode(mode)
            VpnController.switchMode(mode)
        }
    }

    fun setAdBlockMode(mode: AdBlockMode) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.setAdBlockMode(mode)
            val res = MihomoBridge.setAdBlockMode(mode.coreValue)
            if (res.isFailure) {
                _snackbarMessage.value = res.exceptionOrNull()?.message ?: "切换去广告模式失败"
            } else if (vpnState.value == VpnState.RUNNING) {
                _snackbarMessage.value = "去广告已切换：${mode.label}（已生效）"
            }
        }
    }

    private suspend fun ensureCoreWarmedUp(): Boolean {
        if (!MihomoBridge.isCoreAvailable) return false
        if (vpnState.value == VpnState.RUNNING) return true
        val active = profiles.value.firstOrNull { it.id == settings.value.activeProfileId }
            ?: profiles.value.firstOrNull()
            ?: return false
        val cfgFile = profileRepo.getConfigFile(active)
        if (!cfgFile.exists()) return false
        app.preloadGeoDatabases()
        val s = settings.value
        MihomoBridge.setAllowLan(s.allowLan)
        MihomoBridge.setLanAuth(s.lanPort, s.lanUsername, s.lanPassword)
        MihomoBridge.setAdBlockMode(s.adBlockMode.coreValue)
        val homeDir = File(app.filesDir, "mihomo").apply { mkdirs() }.absolutePath
        return MihomoBridge.warmUp(homeDir, cfgFile.absolutePath).isSuccess
    }

    fun selectMainNode(nodeName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (ensureCoreWarmedUp()) {
                val res = VpnController.selectMainNode(nodeName)
                if (res.isFailure) {
                    _snackbarMessage.value = res.exceptionOrNull()?.message ?: "切换节点失败"
                }
            }
        }
    }

    fun selectProxy(groupName: String, proxyName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (ensureCoreWarmedUp()) {
                val res = VpnController.selectProxy(groupName, proxyName)
                if (res.isFailure) {
                    _snackbarMessage.value = res.exceptionOrNull()?.message ?: "切换节点失败"
                }
            }
        }
    }

    fun refreshProxies() {
        viewModelScope.launch(Dispatchers.IO) {
            if (vpnState.value == VpnState.RUNNING) {
                VpnController.refreshProxies()
            } else if (vpnState.value == VpnState.STOPPED && ensureCoreWarmedUp()) {
                VpnController.refreshProxies()
            }
            val active = profiles.value.firstOrNull { it.id == settings.value.activeProfileId }
                ?: profiles.value.firstOrNull()
            if (active != null) {
                val yaml = profileRepo.readConfigContent(active)
                _previewGroups.value = NodeUriParser.extractPreviewProxyGroups(yaml)
                _previewNodes.value = NodeUriParser.extractPreviewNodes(yaml)
            } else {
                _previewGroups.value = emptyList()
                _previewNodes.value = emptyList()
            }
        }
    }

    fun importSingleNodes(name: String, uriText: String) {
        if (uriText.isBlank()) {
            _snackbarMessage.value = "请粘贴节点链接"
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            val res = profileRepo.importFromUrl(name, uriText)
            res.onSuccess { item ->
                settingsRepo.setActiveProfileId(item.id)
                refreshProxies()
                _snackbarMessage.value = "已导入 ${item.nodeCount} 个节点（${item.name}）"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "导入节点失败"
            }
            _isBusy.value = false
        }
    }

    fun testGroupLatency(groupName: String) {
        if (_testingGroup.value != null || _isTestingAll.value) return
        _testingGroup.value = groupName
        viewModelScope.launch(Dispatchers.IO) {
            if (!ensureCoreWarmedUp()) {
                _snackbarMessage.value = "请先导入并选择一个配置文件"
                _testingGroup.value = null
                return@launch
            }
            val result = MihomoBridge.urlTest(groupName)
            if (result.isSuccess) {
                VpnController.refreshProxies()
                _snackbarMessage.value = "$groupName 测速完成"
            } else {
                _snackbarMessage.value = result.exceptionOrNull()?.message ?: "测速失败"
            }
            _testingGroup.value = null
        }
    }

    fun testAllNodes() {
        if (_isTestingAll.value || _testingGroup.value != null) return
        _isTestingAll.value = true
        viewModelScope.launch(Dispatchers.IO) {
            if (!ensureCoreWarmedUp()) {
                _snackbarMessage.value = "请先导入并选择一个配置文件"
                _isTestingAll.value = false
                return@launch
            }
            val result = MihomoBridge.urlTestAll()
            if (result.isSuccess) {
                val map = result.getOrDefault(emptyMap())
                val okCount = map.values.count { it in 1..64999 }
                VpnController.refreshProxies()
                _snackbarMessage.value = "全部测速完成：$okCount / ${map.size} 个节点可用"
            } else {
                _snackbarMessage.value = result.exceptionOrNull()?.message ?: "全部测速失败"
            }
            _isTestingAll.value = false
        }
    }

    fun importProfileUrl(name: String, url: String) {
        if (url.isBlank()) {
            _snackbarMessage.value = "请输入订阅链接"
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            val res = profileRepo.importFromUrl(name, url)
            res.onSuccess { item ->
                if (settings.value.activeProfileId == null) {
                    settingsRepo.setActiveProfileId(item.id)
                }
                refreshProxies()
                _snackbarMessage.value = "已导入：${item.name}"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "导入失败"
            }
            _isBusy.value = false
        }
    }

    fun importLocalYaml(name: String, content: String) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = profileRepo.importLocalYaml(name, content)
            res.onSuccess { item ->
                if (settings.value.activeProfileId == null) {
                    settingsRepo.setActiveProfileId(item.id)
                }
                refreshProxies()
                _snackbarMessage.value = "已导入本地配置：${item.name}"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "导入失败"
            }
            _isBusy.value = false
        }
    }

    fun updateProfile(profile: ProfileItem) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = profileRepo.updateSubscription(profile)
            res.onSuccess {
                _snackbarMessage.value = "已更新：${it.name}"
            }.onFailure {
                _snackbarMessage.value = it.message ?: "更新失败"
            }
            _isBusy.value = false
        }
    }

    fun deleteProfile(profile: ProfileItem) {
        viewModelScope.launch {
            profileRepo.deleteProfile(profile)
            if (settings.value.activeProfileId == profile.id) {
                val next = profileRepo.profiles.value.firstOrNull()?.id
                settingsRepo.setActiveProfileId(next)
            }
            _snackbarMessage.value = "已删除：${profile.name}"
        }
    }

    fun setActiveProfile(profile: ProfileItem) {
        viewModelScope.launch {
            settingsRepo.setActiveProfileId(profile.id)
            refreshProxies()
            _snackbarMessage.value = "已切换配置：${profile.name}"
        }
    }

    suspend fun readProfileYaml(profile: ProfileItem): String = profileRepo.readConfigContent(profile)

    fun saveProfileYaml(profile: ProfileItem, content: String) {
        viewModelScope.launch {
            profileRepo.saveConfigContent(profile, content)
            _snackbarMessage.value = "已保存配置"
        }
    }

    // --- Settings & Karing-style Per-App Proxy ---

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepo.setThemeMode(mode) }
    }

    fun setIpv6Enabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setIpv6Enabled(enabled) }
    }

    fun setBypassPrivateNetworks(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setBypassPrivateNetworks(enabled) }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoStartOnBoot(enabled) }
    }

    fun setAllowLan(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setAllowLan(enabled)
            _snackbarMessage.value = if (enabled) "已允许其他主机接入（端口 ${settings.value.lanPort}，重连生效）"
            else "已关闭局域网共享"
        }
    }

    fun setLanAuth(port: Int, username: String, password: String) {
        viewModelScope.launch {
            settingsRepo.setLanAuth(port, username, password)
            _snackbarMessage.value = "已保存共享端口与鉴权设置（重连生效）"
        }
    }

    fun setPerAppEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setPerAppEnabled(enabled) }
    }

    fun setPerAppMode(mode: PerAppProxyMode) {
        viewModelScope.launch { settingsRepo.setPerAppMode(mode) }
    }

    fun setHideSystemApps(hide: Boolean) {
        viewModelScope.launch { settingsRepo.setHideSystemApps(hide) }
    }

    fun togglePackageSelection(packageName: String) {
        viewModelScope.launch { settingsRepo.togglePackageSelection(packageName) }
    }

    fun setSelectedPackages(packages: Set<String>) {
        viewModelScope.launch { settingsRepo.setSelectedPackages(packages) }
    }

    fun loadInstalledApps(forceRefresh: Boolean = false) {
        if (!forceRefresh && _installedApps.value.isNotEmpty()) return
        viewModelScope.launch {
            _isLoadingApps.value = true
            _installedApps.value = appListRepo.getInstalledApps()
            _isLoadingApps.value = false
        }
    }

    fun getAppIcon(packageName: String): Drawable? = appListRepo.loadAppIcon(packageName)
}
