package com.clashlite.android.ui

import android.app.Application
import android.graphics.drawable.Drawable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.clashlite.android.ClashLiteApp
import com.clashlite.android.core.MihomoBridge
import com.clashlite.android.data.model.AppSettings
import com.clashlite.android.data.model.InstalledAppInfo
import com.clashlite.android.data.model.PerAppProxyMode
import com.clashlite.android.data.model.ProfileItem
import com.clashlite.android.data.model.ProxyGroup
import com.clashlite.android.data.model.ProxyMode
import com.clashlite.android.data.model.ThemeMode
import com.clashlite.android.data.model.TrafficStats
import com.clashlite.android.data.model.VpnState
import com.clashlite.android.service.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ClashLiteApp
    private val settingsRepo = app.settingsRepository
    private val profileRepo = app.profileRepository
    private val appListRepo = app.appListRepository

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val profiles: StateFlow<List<ProfileItem>> = profileRepo.profiles
    val vpnState: StateFlow<VpnState> = VpnController.vpnState
    val traffic: StateFlow<TrafficStats> = VpnController.traffic
    val proxyGroups: StateFlow<List<ProxyGroup>> = VpnController.proxyGroups
    val connectedSinceMs: StateFlow<Long> = VpnController.connectedSinceMs
    val lastError: StateFlow<String?> = VpnController.lastError

    private val _testingGroup = MutableStateFlow<String?>(null)
    val testingGroup: StateFlow<String?> = _testingGroup.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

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

    fun selectProxy(groupName: String, proxyName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = VpnController.selectProxy(groupName, proxyName)
            if (res.isFailure) {
                _snackbarMessage.value = res.exceptionOrNull()?.message ?: "切换节点失败"
            }
        }
    }

    fun refreshProxies() {
        viewModelScope.launch(Dispatchers.IO) {
            VpnController.refreshProxies()
        }
    }

    fun testGroupLatency(groupName: String) {
        if (_testingGroup.value != null) return
        _testingGroup.value = groupName
        viewModelScope.launch(Dispatchers.IO) {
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
