package app.tuyasync.android

import app.tuyasync.core.ConnectionState
import app.tuyasync.core.Dp
import app.tuyasync.core.Ds22000
import app.tuyasync.core.LightState
import app.tuyasync.core.Scenes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.booleanOrNull

/** One-touch actions shared by the Quick Settings tile and the launcher shortcuts. */
object Quick {
    const val ACTION = "app.tuyasync.android.QUICK"
    const val EXTRA = "do"

    const val TOGGLE = "toggle"
    const val OFF = "off"
    const val WARM = "warm"
    const val NIGHT = "night"
    const val SCENE = "scene"

    suspend fun setPower(app: TuyaSyncApp, target: Boolean?) = withLight(app) { repository ->
        withTimeoutOrNull(6_000) { repository.connection.first { it is ConnectionState.Connected } } ?: return@withLight null
        val on = target ?: run {
            val known = withTimeoutOrNull(3_000) { repository.dps.first { it.containsKey(Dp.SWITCH) } }
            !(known?.get(Dp.SWITCH)?.booleanOrNull ?: repository.power.value ?: false)
        }
        if (!on) LiveService.stop(app)
        if (repository.set(Ds22000.power(on))) on else null
    }

    private suspend fun withLight(app: TuyaSyncApp, action: suspend (LightRepository) -> Boolean?): Boolean? {
        val repository = app.repository
        if (repository.profile.value == null) return null
        repository.acquire()
        return try {
            action(repository)
        } finally {
            repository.release(5_000)
        }
    }

    /** Runs [what] against the saved light, connecting briefly if needed. Returns the light's power afterwards. */
    suspend fun run(app: TuyaSyncApp, what: String): Boolean? {
        if (what == TOGGLE) return setPower(app, null)
        return withLight(app) { repository ->
            when (what) {
                OFF -> { LiveService.stop(app); repository.send(Ds22000.power(false)); false }
                WARM -> {
                    LiveService.stop(app); repository.send(Ds22000.power(true) + Ds22000.white(1000, 0)); true }
                NIGHT -> {
                    val preset = app.prefs.whitePresets.first()
                    LiveService.stop(app)
                    val previous = app.prefs.dimWhite?.let { app.prefs.previousColour } ?: LightState.from(repository.dps.value).colour
                    app.prefs.rememberDimWhite(preset, previous)
                    repository.send(Ds22000.power(true) + preset.command())
                    true
                }
                SCENE -> {
                    LiveService.stop(app)
                    val all = Scenes.BUILTIN + app.prefs.customScenes
                    val scene = all.firstOrNull { it.name == app.prefs.lastScene } ?: Scenes.BUILTIN.first()
                    repository.send(*Ds22000.playScene(scene, app.prefs.sceneLevel).toTypedArray())
                    true
                }
                else -> null
            }
        }
    }
}
