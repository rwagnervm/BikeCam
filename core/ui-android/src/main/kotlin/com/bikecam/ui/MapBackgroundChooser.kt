package com.bikecam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.bikecam.hud.MapBackground

/** Escolha do fundo do mini-mapa. Sem a chave do MapTiler no APK, o satélite aparece desativado. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MapBackgroundChooser(selected: MapBackground, satelliteAvailable: Boolean, onSelect: (MapBackground) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MapBackground.entries.forEach { bg ->
            FilterChip(
                selected = selected == bg,
                enabled = bg != MapBackground.SATELLITE || satelliteAvailable,
                onClick = { onSelect(bg) },
                label = { Text(bg.label) },
            )
        }
    }
    Text(
        when {
            selected == MapBackground.SATELLITE && satelliteAvailable ->
                "Fotos de satélite do MapTiler (plano grátis: uso não comercial, 100 mil pedidos por mês). " +
                    "Gasta mais dados que o mapa de ruas. Ficam em cache no celular."
            selected == MapBackground.SATELLITE ->
                "Este APK não tem a chave do MapTiler: o mini-mapa mostra só a trilha."
            selected == MapBackground.NONE -> "O mini-mapa mostra só a trilha, sem baixar nada da internet."
            else -> "Baixa os mapas da região pela internet e guarda em cache. Sem sinal, o mini-mapa mostra só a trilha."
        } + if (!satelliteAvailable && selected != MapBackground.SATELLITE) {
            " Satélite: gere o APK de debug com maptiler.key no local.properties."
        } else {
            ""
        },
        style = MaterialTheme.typography.bodySmall,
    )
}
