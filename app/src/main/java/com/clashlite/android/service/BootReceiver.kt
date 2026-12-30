package com.clashlite.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.clashlite.android.ClashLiteApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Starts ClashVpnService automatically after device boot or app update when enabled.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? ClashLiteApp ?: return@launch
                val settings = app.settingsRepository.getSnapshot()
                if (!settings.autoStartOnBoot) return@launch

                // Only start silently if VPN permission was already granted previously
                if (VpnService.prepare(context) == null) {
                    val serviceIntent = Intent(context, ClashVpnService::class.java).apply {
                        this.action = ClashVpnService.ACTION_START
                    }
                    ContextCompat.startForegroundService(context, serviceIntent)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
