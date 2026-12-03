package com.bikecam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bikecam.AppGraph
import com.bikecam.Permissions
import com.bikecam.gopro.GoProDevice
import com.bikecam.gopro.goProStatusText
import com.bikecam.settings.AppSettings
import kotlinx.coroutines.launch

/** Pareamento da GoPro (o Bluetooth liga o Wi-Fi dela para a lista de vídeos) e fundo do mapa. */
@Composable
fun OverlaySettingsScreen(graph: AppGraph, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val gp by graph.goPro.state.collectAsStateWithLifecycle()
    val results by graph.goPro.scanResults.collectAsStateWithLifecycle()
    val scanning by graph.goPro.scanning.collectAsStateWithLifecycle()
    val st = graph.settings

    DisposableEffect(Unit) { onDispose { graph.goPro.stopScan() } }

    PageScaffold("Ajustes", onBack) {
        SectionTitle("Fundo do mini-mapa")
        MapBackgroundChooser(s.mapBackground, graph.tiles.satelliteAvailable) { scope.launch { st.setMapBackground(it) } }

        if (!Permissions.bluetooth(ctx)) {
            SectionTitle("GoPro")
            Text("Permissão de Bluetooth não concedida. Abra as configurações do app para liberar.")
            return@PageScaffold
        }

        SectionTitle("GoPro escolhida")
        val chosen = s.goPro
        if (chosen == null) {
            Text("Nenhuma. Procure abaixo.", style = MaterialTheme.typography.bodyMedium)
        } else {
            DeviceRow(chosen.name, goProStatusText(gp)) {
                TextButton(onClick = { scope.launch { st.setGoPro(null) } }) { Text("Esquecer") }
            }
        }

        SectionTitle("Encontradas")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { graph.goPro.startScan() }, enabled = !scanning) { Text("Procurar GoPro") }
            if (scanning) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        results.filterNot { it.address == chosen?.address }.forEach { c ->
            DeviceRow(c.name, "${c.rssi} dBm") {
                OutlinedButton(onClick = {
                    graph.goPro.stopScan()
                    scope.launch { st.setGoPro(GoProDevice(c.address, c.name)) }
                }) { Text("Usar") }
            }
        }
        Text(
            "Primeira vez: na GoPro, abra Preferências → Conexões → Conectar dispositivo → GoPro Quik " +
                "(modo de pareamento), procure aqui e toque em “Usar”; aceite o pedido de pareamento do Android. " +
                "Depois disso basta ligar a câmera. Funciona com HERO9 Black ou mais nova (API Open GoPro).",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

@Composable
private fun DeviceRow(title: String, subtitle: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        action()
    }
}
