package com.bikecam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.bikecam.AppGraph
import kotlinx.coroutines.launch

enum class Screen { RENDER, RENDER_LAYOUT, STRAVA, GOPRO_VIDEOS, SETTINGS }

private val Amber = Color(0xFFFFC107)

/** Navegação do BikeCam Overlay: tudo parte da tela “Vídeo com HUD”. */
@Composable
fun OverlayRoot(graph: AppGraph) {
    val incoming = graph.incoming
    var screen by rememberSaveable { mutableStateOf(Screen.RENDER) }
    val home = { screen = Screen.RENDER }
    MaterialTheme(colorScheme = darkColorScheme(primary = Amber, secondary = Amber)) {
        if (screen != Screen.RENDER) BackHandler(onBack = home)
        // Trilha compartilhada por outro app ou volta do login do Strava.
        LaunchedEffect(incoming.track) {
            val uri = incoming.track ?: return@LaunchedEffect
            screen = Screen.RENDER
            incoming.track = null
            graph.scope.launch { graph.render.loadTrack(uri) }
        }
        LaunchedEffect(incoming.stravaCallback) {
            val uri = incoming.stravaCallback ?: return@LaunchedEffect
            screen = Screen.STRAVA
            incoming.stravaCallback = null
            graph.scope.launch { graph.strava.finishLogin(uri) }
        }
        when (screen) {
            Screen.RENDER -> RenderScreen(
                graph = graph,
                onSettings = { screen = Screen.SETTINGS },
                onEditLayout = { screen = Screen.RENDER_LAYOUT },
                onStrava = { screen = Screen.STRAVA },
                onGoProVideos = { screen = Screen.GOPRO_VIDEOS },
            )
            Screen.RENDER_LAYOUT -> RenderLayoutScreen(graph = graph, onBack = home)
            Screen.GOPRO_VIDEOS -> GoProVideosScreen(graph = graph, onBack = home)
            Screen.STRAVA -> StravaScreen(graph = graph, onBack = home)
            Screen.SETTINGS -> OverlaySettingsScreen(graph = graph, onBack = home)
        }
    }
}
