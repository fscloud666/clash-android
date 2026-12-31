package com.clash.android

import android.app.Application
import com.clash.android.data.repository.AppListRepository
import com.clash.android.data.repository.ProfileRepository
import com.clash.android.data.repository.SettingsRepository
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

        // Pre-extract bundled Geo databases in the background so connecting VPN is instant
        appScope.launch {
            preloadGeoDatabases()
        }
    }

    fun preloadGeoDatabases() {
        val homeDir = File(filesDir, "mihomo").apply { mkdirs() }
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
}
