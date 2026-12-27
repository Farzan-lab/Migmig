package app.migmig.vpn

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Connect and disconnect from the notification shade, without opening the app. */
class QuickTile : TileService() {
    override fun onStartListening() {
        VpnState.tileListener = { show() }
        show()
    }

    override fun onStopListening() {
        VpnState.tileListener = null
    }

    private fun show() {
        qsTile?.apply {
            state = if (VpnState.phase == VpnState.Phase.OFF) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        when {
            VpnState.phase != VpnState.Phase.OFF -> MigVpnService.stop(this)
            Store(this).profile == null || VpnService.prepare(this) != null ->
                Compat.openFromTile(this, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else -> MigVpnService.start(this)
        }
    }
}
