package app.tuyasync.android

import android.app.Application

class TuyaSyncApp : Application() {
    val repository: LightRepository by lazy { LightRepository(ProfileStore(this), LanDiscovery(this), prefs) }
    val prefs: Prefs by lazy { Prefs(this) }
    val nowPlaying: NowPlayingWatcher by lazy { NowPlayingWatcher(this) }
    val powerTile by lazy { PowerTileController(this) }

    override fun onCreate() {
        super.onCreate()
        Live.settings.value = prefs.live
    }
}
