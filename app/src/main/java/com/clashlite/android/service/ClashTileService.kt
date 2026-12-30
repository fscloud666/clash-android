package com.clashlite.android.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.clashlite.android.data.model.VpnState

/**
 * Notification Shade Quick Settings Tile (one-tap proxy toggle).
 */
class ClashTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        VpnController.toggleVpn(applicationContext)
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        when (VpnController.vpnState.value) {
            VpnState.RUNNING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "ClashLite"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "已连接"
                }
            }
            VpnState.STARTING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "ClashLite"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "连接中..."
                }
            }
            VpnState.STOPPED, VpnState.STOPPING -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "ClashLite"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "未连接"
                }
            }
        }
        tile.updateTile()
    }
}
