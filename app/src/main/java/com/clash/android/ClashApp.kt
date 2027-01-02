package com.clash.android

import android.app.Application
import com.clash.android.core.MihomoBridge
import com.clash.android.data.repository.AppListRepository
import com.clash.android.data.repository.ProfileRepository
import com.clash.android.data.repository.SettingsRepository
import com.clash.android.service.VpnController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class ClashApp : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var profileRepository: ProfileRepository
        private set

    lateinit var appListRepository: AppListRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        profileRepository = ProfileRepository(this)
        appListRepository = AppListRepository(this)

        // Pre-warm GeoDBs, libgojni.so, and active YAML config in background for instant VPN connect
        appScope.launch {
            preloadGeoDatabases()
            if (MihomoBridge.isCoreAvailable) {
                runCatching {
                    val settings = settingsRepository.getSnapshot()
                    val profiles = profileRepository.profiles.value
                    val active = profiles.firstOrNull { it.id == settings.activeProfileId }
                        ?: profiles.firstOrNull()
                    if (active != null) {
                        val cfgFile = profileRepository.getConfigFile(active)
                        if (cfgFile.exists()) {
                            MihomoBridge.setAllowLan(settings.allowLan)
                            MihomoBridge.setLanAuth(settings.lanPort, settings.lanUsername, settings.lanPassword)
                            MihomoBridge.setAdBlockMode(settings.adBlockMode.coreValue)
                            val homeDir = File(filesDir, "mihomo").apply { mkdirs() }.absolutePath
                            if (MihomoBridge.warmUp(homeDir, cfgFile.absolutePath).isSuccess) {
                                VpnController.refreshProxies()
                            }
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun preloadGeoDatabases() {
        val homeDir = File(filesDir, "mihomo").apply { mkdirs() }
        val geoFiles = listOf(
            "Country.mmdb",
            "ASN.mmdb",
            "geoip.dat",
            "geosite.dat",
            "ad_awavenue.mrs",
            "ad_meta.mrs"
        )
        for (name in geoFiles) {
            val target = File(homeDir, name)
            if (target.exists() && target.length() > 1024L) continue
            runCatching {
                val tmp = File(homeDir, "$name.tmp")
                assets.open(name).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }
}
