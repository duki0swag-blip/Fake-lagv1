package com.example.tunnel

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class TileService : TileService() {

    override fun onStartListening() {
        sync()
    }

    override fun onClick() {
        startService(
            Intent(this, TunService::class.java).setAction(TunService.ACTION_TOGGLE)
        )
        sync()
    }

    private fun sync() {
        val t = qsTile ?: return
        t.state = if (TunService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }
}
