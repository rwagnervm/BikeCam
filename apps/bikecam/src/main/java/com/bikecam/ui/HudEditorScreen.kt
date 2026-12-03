package com.bikecam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bikecam.AppGraph
import com.bikecam.hud.HudWidget
import com.bikecam.recording.RecordingService
import com.bikecam.settings.AppSettings
import com.bikecam.settings.MountOrientation
import com.bikecam.telemetry.SpeedSource
import com.bikecam.telemetry.TelemetrySnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Amber = Color(0xFFFFC107)

/**
 * Editor do HUD da gravação ao vivo (RF04): arraste um mostrador para movê-lo, toque para
 * selecioná-lo e use −/+ para mudar o tamanho. Cada orientação de montagem tem o seu layout. O
 * resultado aparece igual na tela, no vídeo e na foto carimbada, porque todos usam o mesmo HudRenderer.
 */
@Composable
fun HudEditorScreen(graph: AppGraph, service: RecordingService?, onBack: () -> Unit) {
    // Espera o DataStore: começar com AppSettings() padrão perderia o layout salvo.
    val loaded by produceState<AppSettings?>(null) { value = graph.settings.settings.first() }
    val s = loaded
    if (s == null) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    val scope = rememberCoroutineScope()
    val orientation = s.orientation
    val live by graph.telemetry.snapshot.collectAsStateWithLifecycle()
    val sample = remember(live) { withSampleValues(live) }
    LayoutEditor(
        title = "Editando layout ${orientation.label.lowercase()}",
        initial = s.hudLayout(orientation),
        preset = { it.live(orientation) },
        aspectRatio = if (orientation == MountOrientation.LANDSCAPE) 16f / 9f else 9f / 16f,
        tiles = graph.tiles,
        snapshot = sample,
        widgets = HudWidget.entries.filterNot { it.renderOnly },
        onSave = { layout -> scope.launch { graph.settings.setHudLayout(orientation, layout); onBack() } },
        onCancel = onBack,
        background = { if (service != null && !s.ecoMode) CameraPreview(service) },
    )
}

private fun withSampleValues(live: TelemetrySnapshot) = live.copy(
    speedMps = live.speedMps ?: 8.4f,
    speedSource = if (live.speedSource == SpeedSource.NONE) SpeedSource.GPS else live.speedSource,
    avgSpeedMps = live.avgSpeedMps ?: 6.9f,
    distanceM = if (live.distanceM > 0) live.distanceM else 23_450.0,
    heartRateBpm = live.heartRateBpm ?: 142,
    cadenceRpm = live.cadenceRpm ?: 88,
    altitudeM = live.altitudeM ?: 1_042.0,
    gradePercent = live.gradePercent ?: 4.5f,
    elevationGainM = live.elevationGainM ?: 312.0,
    hrConnected = true,
    cscConnected = true,
)
