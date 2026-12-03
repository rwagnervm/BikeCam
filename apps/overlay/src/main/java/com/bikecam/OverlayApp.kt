package com.bikecam

import android.app.Application
import com.bikecam.gopro.GoProController
import com.bikecam.gopro.GoProLibrary
import com.bikecam.gopro.GoProWifi
import com.bikecam.hud.HudFonts
import com.bikecam.hud.MapTiles
import com.bikecam.overlay.BuildConfig
import com.bikecam.render.RenderJobs
import com.bikecam.render.RenderSession
import com.bikecam.settings.SettingsStore
import com.bikecam.strava.StravaClient
import com.bikecam.ui.IncomingIntents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Injeção de dependências manual: um único grafo por processo. */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsStore(app)
    val tiles = MapTiles(app, BuildConfig.MAPTILER_KEY)
    val goPro = GoProController(app, scope)
    val render = RenderSession(app, tiles)
    val renderJobs = RenderJobs()
    val strava = StravaClient(app)
    val incoming = IncomingIntents()
    private val goProWifi = GoProWifi(app, goPro, scope)
    val library = GoProLibrary(app, goPro, goProWifi, settings, scope)
}

/** BikeCam Overlay: vídeo da GoPro (ou de outra câmera) + trilha do Strava ou de arquivo → vídeo com HUD. */
class OverlayApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        HudFonts.load(this) // antes do grafo: os AndroidHudRenderer pegam a fonte ao nascer
        graph = AppGraph(this)
    }
}
