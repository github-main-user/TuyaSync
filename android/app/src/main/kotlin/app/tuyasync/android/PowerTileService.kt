package app.tuyasync.android

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

data class PowerTileState(val name: String?, val on: Boolean)

class PowerTileController(private val app: TuyaSyncApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository = app.repository
    private val target = MutableStateFlow<Boolean?>(null)
    val state = combine(repository.profile, repository.power, target) { profile, power, pending ->
        PowerTileState(profile?.name, pending ?: (power == true))
    }.distinctUntilChanged()

    fun setPower(on: Boolean) {
        if (repository.profile.value == null || target.value != null) return
        target.value = on
        scope.launch {
            try {
                Quick.setPower(app, on)
            } finally {
                target.value = null
            }
        }
    }
}

/** A Quick Settings tile: one tap turns the light on or off without opening the app. */
class PowerTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller get() = (application as TuyaSyncApp).powerTile
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch { controller.state.collect { show(it) } }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val tile = qsTile ?: return
        if (tile.state != Tile.STATE_UNAVAILABLE) controller.setPower(tile.state != Tile.STATE_ACTIVE)
    }

    private fun show(state: PowerTileState) {
        val tile = qsTile ?: return
        val label = state.name ?: getString(R.string.app_name)
        val status = when {
            state.name == null -> Tile.STATE_UNAVAILABLE
            state.on -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (tile.state == status && tile.label == label) return
        tile.label = label
        tile.state = status
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
