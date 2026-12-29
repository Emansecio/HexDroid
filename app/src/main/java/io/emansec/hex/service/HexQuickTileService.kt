package io.emansec.hex.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.emansec.hex.HexApplication

class HexQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val app = HexApplication.instance
        val nextEnabled = !app.preferences.settings.value.bubbleEnabled
        app.preferences.update { it.copy(bubbleEnabled = nextEnabled) }
        if (nextEnabled) {
            HexVoiceService.startIfPermitted(this)
            app.overlayController.syncAttachment()
        } else {
            app.overlayController.detach()
        }
        refreshTileState()
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val enabled = HexApplication.instance.preferences.settings.value.bubbleEnabled
        val canShow = PermissionHelper.inspect(this).canShowBubble
        tile.state = when {
            !canShow -> Tile.STATE_INACTIVE
            enabled -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (enabled && canShow) "Ativo" else "Pausado"
        }
        tile.updateTile()
    }
}
