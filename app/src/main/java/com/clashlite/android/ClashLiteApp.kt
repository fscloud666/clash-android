package com.clashlite.android

import android.app.Application
import com.clashlite.android.data.repository.AppListRepository
import com.clashlite.android.data.repository.ProfileRepository
import com.clashlite.android.data.repository.SettingsRepository

class ClashLiteApp : Application() {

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
