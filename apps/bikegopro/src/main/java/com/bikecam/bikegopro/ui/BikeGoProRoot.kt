package com.bikecam.bikegopro.ui

import android.os.SystemClock
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bikecam.bikegopro.BikeGoProApp
import com.bikecam.telemetry.ble.LinkState
import com.bikecam.gopro.GoProFormat
import com.bikecam.gopro.GoProState
import com.bikecam.gopro.LiveViewState
import com.bikecam.gopro.goProStatusText
import com.bikecam.gopro.remote.GoProRemote
import kotlinx.coroutines.delay

private val Amber = Color(0xFFFFC107)
private val Red = Color(0xFFE53935)
private val Grey = Color(0xFF9E9E9E)

@Composable
fun BikeGoProRoot(app: BikeGoProApp) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Amber, secondary = Amber)) {
        // Sem contentColor, o texto sem cor própria (nome da câmera, lista da busca) saía preto no fundo preto.
        Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            val saved by app.remote.saved.collectAsStateWithLifecycle()
            var pairing by rememberSaveable { mutableStateOf(false) }
            BackHandler(pairing && saved != null) { pairing = false }
            Box(Modifier.systemBarsPadding()) {
                if (saved == null || pairing) {
                    PairScreen(app.remote, onBack = if (saved != null) ({ pairing = false }) else null) { pairing = false }
                } else {
                    RemoteScreen(app, onChangeCamera = { pairing = true })
                }
            }
        }
    }
}

@Composable
private fun RemoteScreen(app: BikeGoProApp, onChangeCamera: () -> Unit) {
    val remote = app.remote
    val gp by remote.state.collectAsStateWithLifecycle()
    val saved by remote.saved.collectAsStateWithLifecycle()
    val wanted by remote.connectWanted.collectAsStateWithLifecycle()
    val busy by remote.commandBusy.collectAsStateWithLifecycle()
    val live by app.liveView.state.collectAsStateWithLifecycle()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(saved?.name ?: "GoPro", style = MaterialTheme.typography.titleLarge)
                Text(goProStatusText(gp), color = Grey, fontSize = 14.sp)
            }
            TextButton(onClick = onChangeCamera) { Text("Trocar") }
        }

        Warnings(gp)
        Readouts(gp, Modifier.padding(vertical = 12.dp))

        if (live != LiveViewState.Off) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF111111)),
            ) {
                if (live == LiveViewState.Live) LivePreview(app)
                val msg = when (val l = live) {
                    is LiveViewState.Starting -> l.step
                    is LiveViewState.Failed -> l.message
                    else -> null
                }
                if (msg != null) {
                    Text(msg, color = if (live is LiveViewState.Failed) Red else Grey, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(16.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (gp.ready && !gp.encoding) {
            OutlinedButton(onClick = { app.liveView.toggle() }) {
                Text(if (live == LiveViewState.Off || live is LiveViewState.Failed) "Prévia ao vivo (Wi-Fi)" else "Fechar a prévia")
            }
        }

        Spacer(Modifier.height(16.dp))
        RecordButton(gp, busy) { remote.toggleRecording() }
        Spacer(Modifier.height(16.dp))
        Button(onClick = { remote.hilight() }, enabled = gp.ready && gp.encoding) { Text("HiLight") }

        Notice(remote)

        Spacer(Modifier.height(24.dp))
        if (wanted && (gp.link == LinkState.RECONNECTING || gp.link == LinkState.DISCONNECTED)) {
            // Ela volta sozinha (nova tentativa a cada 15 s, no máximo); aqui tenta na hora.
            Button(onClick = { remote.connect() }) { Text("Conectar agora") }
            Spacer(Modifier.height(8.dp))
        }
        if (wanted) {
            OutlinedButton(onClick = { app.liveView.stop(); remote.release() }) { Text("Liberar câmera") }
            Text(
                "Desconecta e deixa a GoPro livre para o relógio (ela aceita uma conexão por vez).",
                color = Grey, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            Button(onClick = { remote.connect() }) { Text("Conectar") }
        }
    }
}

/** Botão grande redondo: vermelho para gravar; com o tempo gravado e "PARAR" durante a gravação. */
@Composable
private fun RecordButton(gp: GoProState, busy: Boolean, onClick: () -> Unit) {
    val recording = gp.ready && gp.encoding
    val now by produceState(System.currentTimeMillis(), recording) {
        while (recording) {
            value = System.currentTimeMillis()
            delay(250)
        }
    }
    val seconds = gp.recordingSeconds(now)
    Box(
        Modifier
            .size(200.dp)
            .clip(CircleShape)
            .background(if (!gp.ready) Color(0xFF333333) else if (recording) Color(0xFF222222) else Red)
            .border(6.dp, if (recording) Red else Color.White, CircleShape)
            .clickable(enabled = gp.ready && !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(color = Color.White)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (seconds != null) Text(GoProFormat.clock(seconds), fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(if (recording) "PARAR" else "GRAVAR", fontSize = if (recording) 18.sp else 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }
}

@Composable
private fun Readouts(gp: GoProState, modifier: Modifier = Modifier) {
    val ready = gp.ready
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Readout("Bateria", gp.batteryPercent?.takeIf { ready }?.let { "$it%" }, warn = (gp.batteryPercent ?: 100) <= 15)
        Readout("Cartão", gp.sdCard?.takeIf { ready }?.label, warn = gp.sdCard?.problem == true)
        Readout("Livre", gp.sdRemainingKb?.takeIf { ready }?.let(GoProFormat::space))
        Readout("Vídeo", gp.remainingVideoSeconds?.takeIf { ready }?.let(GoProFormat::remaining), warn = (gp.remainingVideoSeconds ?: Long.MAX_VALUE) < 15 * 60)
    }
}

@Composable
private fun Readout(label: String, value: String?, warn: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value ?: "–", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = if (warn && value != null) Red else Color.White)
        Text(label, fontSize = 12.sp, color = Grey)
    }
}

@Composable
private fun Warnings(gp: GoProState) {
    if (!gp.ready) return
    val list = buildList {
        if (gp.overheating) add("A GoPro está superaquecendo")
        if (gp.cold) add("A GoPro está fria demais para gravar")
        gp.sdCard?.takeIf { it.problem }?.let { add("Cartão: ${it.label}") }
    }
    list.forEach { Text(it, color = Red, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
}

@Composable
private fun Notice(remote: GoProRemote) {
    val notice by remote.notice.collectAsStateWithLifecycle()
    val n = notice ?: return
    val visible by produceState(true, n) {
        value = true
        delay((NOTICE_MS - (SystemClock.elapsedRealtime() - n.atMs)).coerceAtLeast(0))
        value = false
    }
    if (visible) Text(n.text, color = if (n.isError) Red else Amber, modifier = Modifier.padding(top = 12.dp))
}

private const val NOTICE_MS = 4_000L

/** Imagem da GoPro numa SurfaceView entregue ao player. */
@Composable
private fun LivePreview(app: BikeGoProApp) {
    DisposableEffect(Unit) { onDispose { app.liveView.attach(null) } }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx -> SurfaceView(ctx).also { app.liveView.attach(it) } },
    )
}

@Composable
private fun PairScreen(remote: GoProRemote, onBack: (() -> Unit)?, onChosen: () -> Unit) {
    val results by remote.controller.scanResults.collectAsStateWithLifecycle()
    val scanning by remote.controller.scanning.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        remote.startScan()
        onDispose { remote.stopScan() }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) TextButton(onClick = onBack) { Text("← Voltar") }
            Text("Escolher a GoPro", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
            if (scanning) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        Text(
            "Primeira vez: na GoPro, abra Preferências → Conexões → Conectar dispositivo → GoPro Quik. " +
                "Depois basta ligar a câmera. HERO9 Black ou mais nova.",
            color = Grey, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp),
        )
        results.forEach { c ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { remote.choose(c); onChosen() }
                    .padding(vertical = 12.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(c.name, Modifier.weight(1f), fontSize = 17.sp)
                Text("${c.rssi} dBm", color = Grey, fontSize = 12.sp)
            }
        }
        if (!scanning) {
            if (results.isEmpty()) Text("Nenhuma GoPro encontrada.", color = Grey, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = { remote.startScan() }, modifier = Modifier.padding(top = 8.dp)) { Text("Procurar de novo") }
        }
    }
}
