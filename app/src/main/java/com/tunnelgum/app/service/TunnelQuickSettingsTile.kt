package com.tunnelgum.app.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.tunnelgum.app.TunnelGumApplication
import com.tunnelgum.app.domain.model.TunnelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class TunnelQuickSettingsTile : TileService() {
    private var tileScope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        tileScope = scope
        val container = (application as TunnelGumApplication).container
        scope.launch {
            container.tunnelController.tunnelState.collect { state ->
                renderTile(state)
            }
        }
    }

    override fun onStopListening() {
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val container = (application as TunnelGumApplication).container
        val controller = container.tunnelController
        when (controller.tunnelState.value) {
            is TunnelState.Connected,
            is TunnelState.Connecting,
            is TunnelState.Reconnecting,
            -> controller.disconnect("Disconnected from Quick Settings")

            TunnelState.Disconnected,
            is TunnelState.Error,
            is TunnelState.Disconnecting,
            -> {
                tileScope?.launch {
                    val target =
                        container.profileRepository.getPinnedProfile()
                            ?: container.settingsStore.settings.value.lastUsedProfileId?.let {
                                container.profileRepository.getProfile(it)
                            }
                            ?: container.profileRepository.getAllProfiles().firstOrNull()
                    if (target != null) {
                        controller.connect(target)
                    }
                }
            }
        }
    }

    private fun renderTile(state: TunnelState) {
        val tile = qsTile ?: return
        tile.label = "Tunnel Gum"
        when (state) {
            is TunnelState.Connected -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "${state.profileName} · Connected"
            }
            is TunnelState.Connecting -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "${state.profileName} · Connecting"
            }
            is TunnelState.Reconnecting -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "${state.profileName} · Retrying"
            }
            is TunnelState.Error -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Error"
            }
            is TunnelState.Disconnecting -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Disconnecting"
            }
            TunnelState.Disconnected -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Disconnected"
            }
        }
        tile.updateTile()
    }
}
