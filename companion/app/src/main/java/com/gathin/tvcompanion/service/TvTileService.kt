package com.gathin.tvcompanion.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.tv.TvPower
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The "TV" tile in quick settings: lit while the TV is on, a tap turns it off or on; unavailable
 * while no key reaches the stick. A long press opens the app (MainActivity takes QS_TILE_PREFERENCES).
 */
class TvTileService : TileService() {

    private var watch: Job? = null

    override fun onStartListening() {
        watch = CoroutineScope(Dispatchers.Main).launch { CompanionApp.link.power.collect(::show) }
    }

    override fun onStopListening() {
        watch?.cancel()
        watch = null
    }

    override fun onClick() {
        val link = CompanionApp.link
        when (link.power.value) {
            TvPower.ON -> link.turnTvOff()
            TvPower.OFF -> link.turnTvOn()
            TvPower.UNAVAILABLE -> Unit
        }
    }

    override fun onTileAdded() {
        CompanionApp.link.store.tileAdded = true
    }

    override fun onTileRemoved() {
        CompanionApp.link.store.tileAdded = false
    }

    private fun show(power: TvPower) {
        val tile = qsTile ?: return
        tile.state = when (power) {
            TvPower.ON -> Tile.STATE_ACTIVE
            TvPower.OFF -> Tile.STATE_INACTIVE
            TvPower.UNAVAILABLE -> Tile.STATE_UNAVAILABLE
        }
        tile.subtitle = getString(when (power) {
            TvPower.ON -> R.string.tile_on
            TvPower.OFF -> R.string.tile_off
            TvPower.UNAVAILABLE -> R.string.tile_unavailable
        })
        tile.updateTile()
    }
}
