package app.taildots.vpn

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.taildots.R

abstract class TaildotsVpnTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun { act() }
    }

    protected open fun act() {}

    protected fun updateTile() {
        val tile = qsTile ?: return
        val stateStore: VpnStateStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStateStore>() }.getOrNull()
        val store: VpnStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStore>() }.getOrNull()
        val state = stateStore?.state?.value ?: VpnState()
        val ready = store?.state?.value
        val unreadable = ready is VpnStoreState.Unreadable
        tile.state = when {
            unreadable -> Tile.STATE_INACTIVE
            state.phase == VpnPhase.On || state.phase == VpnPhase.Connecting || state.phase == VpnPhase.Blocked -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = if (unreadable) "Open taildots" else "taildots"
        tile.subtitle = when {
            unreadable -> "Open taildots"
            state.phase == VpnPhase.On -> "On"
            state.phase == VpnPhase.Connecting -> "Connecting"
            state.phase == VpnPhase.Paused -> "Paused"
            state.phase == VpnPhase.Blocked -> "Blocked"
            state.phase == VpnPhase.Error -> "Error"
            else -> "Off"
        }
        runCatching { tile.icon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_vpn) }
        tile.updateTile()
    }
}

class TaildotsTileService : TaildotsVpnTileService()

class ProfileTileService0 : TaildotsVpnTileService()
class ProfileTileService1 : TaildotsVpnTileService()
class ProfileTileService2 : TaildotsVpnTileService()
