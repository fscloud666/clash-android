package com.clash.android.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.clash.android.data.model.AdBlockMode
import com.clash.android.data.model.AppSettings
import com.clash.android.data.model.PerAppProxyMode
import com.clash.android.data.model.ProxyMode
import com.clash.android.data.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "clash_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val PROXY_MODE = stringPreferencesKey("proxy_mode")
        val AD_BLOCK_MODE = stringPreferencesKey("ad_block_mode")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PER_APP_ENABLED = booleanPreferencesKey("per_app_enabled")
        val PER_APP_MODE = stringPreferencesKey("per_app_mode")
        val SELECTED_PACKAGES = stringSetPreferencesKey("selected_packages")
        val HIDE_SYSTEM_APPS = booleanPreferencesKey("hide_system_apps")
        val IPV6_ENABLED = booleanPreferencesKey("ipv6_enabled")
        val BYPASS_PRIVATE = booleanPreferencesKey("bypass_private")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val ALLOW_LAN = booleanPreferencesKey("allow_lan")
        val LAN_PORT = intPreferencesKey("lan_port")
        val LAN_USERNAME = stringPreferencesKey("lan_username")
        val LAN_PASSWORD = stringPreferencesKey("lan_password")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            proxyMode = runCatching {
                ProxyMode.valueOf(prefs[Keys.PROXY_MODE] ?: ProxyMode.RULE.name)
            }.getOrDefault(ProxyMode.RULE),
            adBlockMode = runCatching {
                AdBlockMode.valueOf(prefs[Keys.AD_BLOCK_MODE] ?: AdBlockMode.OFF.name)
            }.getOrDefault(AdBlockMode.OFF),
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
            perAppEnabled = prefs[Keys.PER_APP_ENABLED] ?: false,
            perAppMode = runCatching {
                PerAppProxyMode.valueOf(prefs[Keys.PER_APP_MODE] ?: PerAppProxyMode.BYPASS.name)
            }.getOrDefault(PerAppProxyMode.BYPASS),
            selectedPackages = prefs[Keys.SELECTED_PACKAGES] ?: emptySet(),
            hideSystemApps = prefs[Keys.HIDE_SYSTEM_APPS] ?: true,
            ipv6Enabled = prefs[Keys.IPV6_ENABLED] ?: false,
            bypassPrivateNetworks = prefs[Keys.BYPASS_PRIVATE] ?: true,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: false,
            allowLan = prefs[Keys.ALLOW_LAN] ?: false,
            lanPort = prefs[Keys.LAN_PORT] ?: 7890,
            lanUsername = prefs[Keys.LAN_USERNAME] ?: "",
            lanPassword = prefs[Keys.LAN_PASSWORD] ?: "",
            activeProfileId = prefs[Keys.ACTIVE_PROFILE_ID]
        )
    }

    suspend fun getSnapshot(): AppSettings = settingsFlow.first()

    suspend fun setProxyMode(mode: ProxyMode) {
        context.settingsDataStore.edit { it[Keys.PROXY_MODE] = mode.name }
    }

    suspend fun setAdBlockMode(mode: AdBlockMode) {
        context.settingsDataStore.edit { it[Keys.AD_BLOCK_MODE] = mode.name }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setPerAppEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.PER_APP_ENABLED] = enabled }
    }

    suspend fun setPerAppMode(mode: PerAppProxyMode) {
        context.settingsDataStore.edit { it[Keys.PER_APP_MODE] = mode.name }
    }

    suspend fun setHideSystemApps(hide: Boolean) {
        context.settingsDataStore.edit { it[Keys.HIDE_SYSTEM_APPS] = hide }
    }

    suspend fun togglePackageSelection(packageName: String) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.SELECTED_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(packageName)) {
                current.remove(packageName)
            }
            prefs[Keys.SELECTED_PACKAGES] = current
        }
    }

    suspend fun setSelectedPackages(packages: Set<String>) {
        context.settingsDataStore.edit { it[Keys.SELECTED_PACKAGES] = packages }
    }

    suspend fun setIpv6Enabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.IPV6_ENABLED] = enabled }
    }

    suspend fun setBypassPrivateNetworks(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.BYPASS_PRIVATE] = enabled }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun setAllowLan(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ALLOW_LAN] = enabled }
    }

    suspend fun setLanAuth(port: Int, username: String, password: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.LAN_PORT] = port.coerceIn(1024, 65535)
            prefs[Keys.LAN_USERNAME] = username.trim()
            prefs[Keys.LAN_PASSWORD] = password
        }
    }

    suspend fun setActiveProfileId(id: String?) {
        context.settingsDataStore.edit { prefs ->
            if (id == null) prefs.remove(Keys.ACTIVE_PROFILE_ID)
            else prefs[Keys.ACTIVE_PROFILE_ID] = id
        }
    }
}
