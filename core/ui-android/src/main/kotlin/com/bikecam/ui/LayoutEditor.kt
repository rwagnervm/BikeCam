package com.bikecam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bikecam.hud.AndroidHudRenderer
import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudPreset
import com.bikecam.hud.HudRect
import com.bikecam.hud.HudStyle
import com.bikecam.hud.HudTheme
import com.bikecam.hud.HudWidget
import com.bikecam.hud.TileSource
import com.bikecam.hud.WidgetPlacement
import com.bikecam.telemetry.TelemetrySnapshot
import java.util.Locale

/**
 * Editor genérico de layout: fundo qualquer (câmera ao vivo ou quadro de vídeo), HUD desenhado por
 * cima com [snapshot] e só os [widgets] da lista podem ser ligados. [extraButtons] entra na coluna de
 * botões (ex.: exportar/importar) e recebe o layout atual e um jeito de trocá-lo.
 */
@Composable
fun LayoutEditor(
    title: String,
    initial: HudLayout,
    preset: (HudPreset) -> HudLayout,
    aspectRatio: Float,
    tiles: TileSource?,
    snapshot: TelemetrySnapshot,
    widgets: List<HudWidget>,
    onSave: (HudLayout) -> Unit,
    onCancel: () -> Unit,
    background: @Composable BoxScope.() -> Unit,
    extraButtons: @Composable ColumnScope.(layout: HudLayout, setLayout: (HudLayout) -> Unit) -> Unit = { _, _ -> },
) {
    var layout by remember { mutableStateOf(initial) }
    var selected by remember { mutableStateOf<HudWidget?>(null) }
    var showList by remember { mutableStateOf(false) }
    var showLook by remember { mutableStateOf(false) }
    val bounds = remember { HashMap<HudWidget, HudRect>() }
    val renderer = remember(tiles) { AndroidHudRenderer(tiles) }
    // Só os mostradores da lista são desenhados/selecionáveis.
    val drawn = layout.onlyAvailable(widgets.toSet())

    // Sobrepostos: o menor ganha (o perfil de ponta a ponta fica por baixo de outros mostradores).
    fun hit(x: Float, y: Float): HudWidget? =
        drawn.placements.filter { it.enabled && bounds[it.widget]?.contains(x, y) == true }
            .minByOrNull { p -> bounds[p.widget]?.let { it.width * it.height } ?: 0f }?.widget

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier
                .align(Alignment.Center)
                .aspectRatio(aspectRatio)
                .background(Color(0xFF263238)),
        ) {
            background()
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { pos -> selected = hit(pos.x, pos.y) })
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { pos -> selected = hit(pos.x, pos.y) },
                        ) { change, drag ->
                            val w = selected ?: return@detectDragGestures
                            change.consume()
                            layout = layout.update(w) {
                                it.copy(
                                    x = (it.x + drag.x / size.width).coerceIn(0f, 1f),
                                    y = (it.y + drag.y / size.height).coerceIn(0f, 1f),
                                )
                            }
                        }
                    },
            ) {
                drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, snapshot, drawn, bounds) }
                selected?.let { bounds[it] }?.let { r ->
                    val m = 3.dp.toPx()
                    drawRect(
                        Amber,
                        topLeft = Offset(r.left - m, r.top - m),
                        size = Size(r.width + 2 * m, r.height + 2 * m),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }

        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SmallButton("Salvar", highlighted = true) { onSave(layout) }
            SmallButton("Cancelar", onClick = onCancel)
            SmallButton("Mostradores") { showList = true }
            SmallButton("Aparência") { showLook = true }
            extraButtons(layout) { layout = it; selected = null }
        }

        val sel = selected?.let { layout[it] }
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .background(Color(0xCC000000), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (sel == null) {
                Text("$title · toque num mostrador para selecionar, arraste para mover", color = Color.White, fontSize = 12.sp)
            } else {
                Text(sel.widget.label, color = Amber, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(String.format(Locale.US, "%.0f%%", sel.scale * 100), color = Color.White, fontSize = 12.sp)
                SmallButton("−") { layout = layout.update(sel.widget) { it.copy(scale = stepScale(it.scale, -SCALE_STEP)) } }
                SmallButton("+") { layout = layout.update(sel.widget) { it.copy(scale = stepScale(it.scale, SCALE_STEP)) } }
                if (sel.widget.styles.size > 1) {
                    SmallButton(sel.style.label) {
                        layout = layout.update(sel.widget) { it.copy(style = nextStyle(it)) }
                    }
                }
                SmallButton("Ocultar") {
                    layout = layout.update(sel.widget) { it.copy(enabled = false) }
                    selected = null
                }
            }
        }
    }

    if (showLook) {
        LookDialog(
            theme = layout.theme,
            onPreset = { layout = preset(it); selected = null },
            onTheme = { layout = layout.copy(theme = it) },
            onDismiss = { showLook = false },
        )
    }
    if (showList) {
        AlertDialog(
            onDismissRequest = { showList = false },
            confirmButton = { TextButton(onClick = { showList = false }) { Text("OK") } },
            title = { Text("Mostradores") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    layout.placements.filter { it.widget in widgets }.sortedBy { it.widget.ordinal }.forEach { p ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { layout = layout.update(p.widget) { it.copy(enabled = !it.enabled) } },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = p.enabled,
                                onCheckedChange = { on -> layout = layout.update(p.widget) { it.copy(enabled = on) } },
                            )
                            Text(p.widget.label)
                        }
                    }
                }
            },
        )
    }
}

/** Modelos prontos (trocam posições, estilos e cores de uma vez) e cores do HUD. */
@Composable
private fun LookDialog(theme: HudTheme, onPreset: (HudPreset) -> Unit, onTheme: (HudTheme) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        title = { Text("Aparência") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Modelo pronto (substitui o layout atual)", fontSize = 13.sp)
                HudPreset.entries.forEach { p ->
                    TextButton(onClick = { onPreset(p); onDismiss() }) { Text(p.label) }
                }
                Text("Cores", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                HudTheme.entries.forEach { t ->
                    Row(Modifier.fillMaxWidth().clickable { onTheme(t) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = t == theme, onClick = { onTheme(t) })
                        Text(t.label)
                    }
                }
            }
        },
    )
}

private fun nextStyle(p: WidgetPlacement): HudStyle {
    val styles = p.widget.styles
    return styles[(styles.indexOf(p.style) + 1) % styles.size]
}

private fun stepScale(current: Float, delta: Float): Float =
    (Math.round((current + delta) * 10f) / 10f).coerceIn(HudLayout.MIN_SCALE, HudLayout.MAX_SCALE)

/** Preenche o que estiver vazio com valores típicos, para o tamanho das caixas ficar realista. */

private val Amber = Color(0xFFFFC107)

private const val SCALE_STEP = 0.1f
