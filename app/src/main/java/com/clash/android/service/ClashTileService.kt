package com.clash.android.service

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.clash.android.data.model.VpnState

/**
 * Notification Shade Quick Settings Tile (one-tap proxy toggle).
 * Handles Android 14+ PendingIntent requirement when VPN permission hasn't been granted yet.
 */
class ClashTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val isStopped = VpnController.vpnState.value == VpnState.STOPPED ||
            VpnController.vpnState.value == VpnState.STOPPING

        if (isStopped && VpnService.prepare(applicationContext) != null) {
            val helper = Intent(this, VpnPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    2001,
                    helper,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(helper)
            }
            return
        }

        VpnController.toggleVpn(applicationContext)
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        when (VpnController.vpnState.value) {
            VpnState.RUNNING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Clash"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "已连接"
                }
            }
            VpnState.STARTING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Clash"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "连接中..."
                }
            }
            VpnState.STOPPED, VpnState.STOPPING -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "Clash"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "未连接"
                }
            }
        }
        tile.updateTile()
    }
}
