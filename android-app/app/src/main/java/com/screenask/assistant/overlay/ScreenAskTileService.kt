package com.screenask.assistant.overlay

import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.screenask.assistant.MainActivity
import com.screenask.assistant.capture.AccessibilitySetupActivity
import com.screenask.assistant.capture.ScreenCaptureGateway

class ScreenAskTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (OverlayService.isRunning()) {
            OverlayService.stop(this)
            qsTile?.state = Tile.STATE_INACTIVE
        } else {
            if (ScreenCaptureGateway.isAccessibilityCaptureReady(this)) {
                OverlayService.start(this)
                qsTile?.state = Tile.STATE_ACTIVE
            } else {
                startActivity(AccessibilitySetupActivity.createStartOverlayIntent(this))
                qsTile?.state = Tile.STATE_INACTIVE
            }
        }
        qsTile?.updateTile()
    }

    private fun refreshTile() {
        qsTile?.state = if (OverlayService.isRunning()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        qsTile?.updateTile()
    }
}
