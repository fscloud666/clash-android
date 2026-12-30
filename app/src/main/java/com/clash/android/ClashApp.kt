package com.clash.android

import android.app.Application
import com.clash.android.data.repository.AppListRepository
import com.clash.android.data.repository.ProfileRepository
import com.clash.android.data.repository.SettingsRepository

class ClashApp : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var profileRepository: ProfileRepository
        private set

    lateinit var appListRepository: AppListRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        profileRepository = ProfileRepository(this)
        appListRepository = AppListRepository(this)
    }
}
