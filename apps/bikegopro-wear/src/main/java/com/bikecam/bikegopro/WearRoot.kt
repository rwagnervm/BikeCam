package com.bikecam.bikegopro

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bikecam.telemetry.ble.LinkState
import com.bikecam.gopro.GoProFormat
import com.bikecam.gopro.GoProState
import com.bikecam.gopro.goProStatusText
import com.bikecam.gopro.remote.GoProRemote
import kotlinx.coroutines.delay

private val Red = Color(0xFFE53935)
private val Amber = Color(0xFFFFC107)
private val Grey = Color(0xFFAAAAAA)

@Composable
fun WearRoot(remote: GoProRemote, onClose: () -> Unit) {
    MaterialTheme {
        AppScaffold {
            val saved by remote.saved.collectAsStateWithLifecycle()
            var pairing by rememberSaveable { mutableStateOf(false) }
            BackHandler(pairing && saved != null) { pairing = false }
            if (saved == null || pairing) {
                PairScreen(remote) { pairing = false }
            } else {
                RemoteScreen(remote, onChangeCamera = { pairing = true }, onClose = onClose)
            }
        }
    }
}

@Composable
private fun RemoteScreen(remote: GoProRemote, onChangeCamera: () -> Unit, onClose: () -> Unit) {
    val gp by remote.state.collectAsStateWithLifecycle()
    val saved by remote.saved.collectAsStateWithLifecycle()
    val wanted by remote.connectWanted.collectAsStateWithLifecycle()
    val busy by remote.commandBusy.collectAsStateWithLifecycle()
    val list = rememberScalingLazyListState(initialCenterItemIndex = 1)

    ScreenScaffold(scrollState = list) { padding ->
        ScalingLazyColumn(state = list, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(saved?.name ?: "GoPro", fontSize = 13.sp, color = Grey)
                    Text(goProStatusText(gp), fontSize = 12.sp, textAlign = TextAlign.Center)
                }
            }
            item { RecordButton(gp, busy) { remote.toggleRecording() } }
            item { Notice(remote) }
            item {
                Button(
                    onClick = { remote.hilight() },
                    enabled = gp.ready && gp.encoding,
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Label("HiLight") }
            }
            if (gp.ready) {
                item { Readouts(gp) }
            }
            if (wanted && (gp.link == LinkState.RECONNECTING || gp.link == LinkState.DISCONNECTED)) {
                item { Button(onClick = { remote.connect() }, modifier = Modifier.fillMaxWidth()) { Label("Conectar agora") } }
            }
            item {
                if (wanted) {
                    Button(onClick = { remote.release() }, colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.fillMaxWidth()) {
                        Label("Liberar câmera")
                    }
                } else {
                    Button(onClick = { remote.connect() }, modifier = Modifier.fillMaxWidth()) { Label("Conectar") }
                }
            }
            item {
                Button(onClick = onChangeCamera, colors = ButtonDefaults.outlinedButtonColors(), modifier = Modifier.fillMaxWidth()) {
                    Label("Trocar câmera")
                }
            }
            // Sem câmera conectada não há o que manter aberto: solta a conexão (e o serviço) e sai.
            if (gp.link != LinkState.CONNECTED) {
                item {
                    Button(
                        onClick = { remote.release(); onClose() },
                        colors = ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Label("Fechar") }
                }
            }
        }
    }
}

/** Tecla grande redonda: vermelha para gravar; tempo gravado e "PARAR" durante a gravação. */
@Composable
private fun RecordButton(gp: GoProState, busy: Boolean, onClick: () -> Unit) {
    val recording = gp.ready && gp.encoding
    val now by produceState(System.currentTimeMillis(), recording) {
        while (recording) {
            value = System.currentTimeMillis()
            delay(500)
        }
    }
    val seconds = gp.recordingSeconds(now)
    Box(
        Modifier
            .size(116.dp)
            .clip(CircleShape)
            .background(if (!gp.ready) Color(0xFF333333) else if (recording) Color(0xFF202020) else Red)
            .border(5.dp, if (recording) Red else Color.White, CircleShape)
            .clickable(enabled = gp.ready && !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (seconds != null) Text(GoProFormat.clock(seconds), fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                when {
                    busy -> "…"
                    recording -> "PARAR"
                    else -> "GRAVAR"
                },
                fontSize = if (recording) 14.sp else 18.sp, fontWeight = FontWeight.Bold, color = Color.White,
            )
        }
    }
}

@Composable
private fun Readouts(gp: GoProState) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        val warnings = buildList {
            if (gp.overheating) add("Superaquecendo")
            if (gp.cold) add("Fria demais")
            gp.sdCard?.takeIf { it.problem }?.let { add("Cartão: ${it.label}") }
        }
        warnings.forEach { Text(it, color = Red, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
        val card = listOfNotNull(
            gp.sdCard?.takeIf { !it.problem }?.let { "Cartão ${it.label}" },
            gp.sdRemainingKb?.let { "${GoProFormat.space(it)} livres" },
        ).joinToString(" · ")
        if (card.isNotEmpty()) Text(card, fontSize = 12.sp, textAlign = TextAlign.Center)
        gp.remainingVideoSeconds?.let {
            Text("Cabem ${GoProFormat.remaining(it)} de vídeo", fontSize = 12.sp, textAlign = TextAlign.Center, color = if (it < 15 * 60) Red else Color.Unspecified)
        }
    }
}

@Composable
private fun Notice(remote: GoProRemote) {
    val notice by remote.notice.collectAsStateWithLifecycle()
    val n = notice
    val visible by produceState(false, n) {
        if (n == null) return@produceState
        value = true
        delay((NOTICE_MS - (SystemClock.elapsedRealtime() - n.atMs)).coerceAtLeast(0))
        value = false
    }
    if (n != null && visible) {
        Text(n.text, color = if (n.isError) Red else Amber, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 8.dp))
    }
}

private const val NOTICE_MS = 4_000L

/** Texto de botão centralizado (os botões do Wear alinham à esquerda). */
@Composable
private fun Label(text: String) {
    Text(text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun PairScreen(remote: GoProRemote, onChosen: () -> Unit) {
    val results by remote.controller.scanResults.collectAsStateWithLifecycle()
    val scanning by remote.controller.scanning.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        remote.startScan()
        onDispose { remote.stopScan() }
    }
    val list = rememberScalingLazyListState()
    ScreenScaffold(scrollState = list) { padding ->
        ScalingLazyColumn(state = list, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item { Text(if (scanning) "Procurando GoPro…" else "Escolher a GoPro", fontWeight = FontWeight.Bold) }
            results.forEach { c ->
                item {
                    Button(onClick = { remote.choose(c); onChosen() }, modifier = Modifier.fillMaxWidth()) { Label(c.name) }
                }
            }
            if (!scanning) {
                item {
                    Button(onClick = { remote.startScan() }, colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.fillMaxWidth()) {
                        Label("Procurar de novo")
                    }
                }
            }
            item {
                Text(
                    "Na GoPro: Preferências → Conexões → Conectar dispositivo → GoPro Quik.",
                    fontSize = 11.sp, color = Grey, textAlign = TextAlign.Center,
                )
            }
        }
    }
}
