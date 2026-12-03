package com.bikecam.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bikecam.AppGraph
import com.bikecam.gopro.GoProHttp
import com.bikecam.gopro.GoProRecording
import com.bikecam.gopro.LibraryLink
import com.bikecam.gopro.LibraryState
import com.bikecam.gopro.PhoneGoProVideos
import com.bikecam.gopro.PhoneRecording
import com.bikecam.gopro.PhoneVideo
import com.bikecam.gopro.PhoneVideoMatch
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Amber = Color(0xFFFFC107)
private val Green = Color(0xFF81C784)
private val Red = Color(0xFFFF5252)
private val Muted = Color(0xFFB0BEC5)

/** Vídeos da GoPro (no celular e no cartão da câmera) para escolher o que recebe o HUD. */
@Composable
fun GoProVideosScreen(graph: AppGraph, onBack: () -> Unit) {
    val library = graph.library
    val state by library.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(Unit) {
        library.onScreenOpened()
        onStopOrDispose { library.onScreenClosed() }
    }
    val use: (List<PhoneVideo>) -> Unit = { parts ->
        // No escopo do app: continua se a tela for recriada no meio.
        graph.scope.launch { graph.render.loadVideos(parts.map { it.uri.toUri() }) }
        onBack()
    }

    PageScaffold("Vídeos da GoPro", onBack) {
        state.error?.let { Text(it, color = Red, modifier = Modifier.padding(vertical = 6.dp)) }
        CameraSection(graph, state, use)
        PhoneSection(graph, state, use)
    }
}

@Composable
private fun CameraSection(graph: AppGraph, state: LibraryState, use: (List<PhoneVideo>) -> Unit) {
    val library = graph.library
    var limit by remember { mutableIntStateOf(PAGE) }
    SectionTitle("Na câmera")
    if (!library.supported) {
        Text("Ler o cartão da GoPro precisa do Android 10 ou mais novo.", color = Muted)
        return
    }
    when (val link = state.link) {
        is LibraryLink.Connecting -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.height(20.dp).aspectRatio(1f), strokeWidth = 2.dp)
            Text(link.step, Modifier.padding(start = 8.dp))
        }
        is LibraryLink.Failed -> Text(link.message, color = Red)
        LibraryLink.Online -> Text("Conectado · ${state.camera.size} gravações", color = Green, fontSize = 13.sp)
        LibraryLink.Off -> Text(
            "Ligue a GoPro e deixe-a perto. O Android pode pedir para confirmar a conexão ao Wi-Fi dela.",
            color = Muted, fontSize = 13.sp,
        )
    }
    if (state.link !is LibraryLink.Connecting && !state.downloading) {
        OutlinedButton(onClick = { library.connect() }, modifier = Modifier.padding(vertical = 6.dp)) {
            Text(if (state.link == LibraryLink.Online) "Atualizar" else "Conectar à câmera")
        }
    }
    val offsetMs = remember(state.camera, state.phone) { PhoneVideoMatch.cameraOffsetMs(state.camera, state.phone) }
    for (r in state.camera.take(limit)) {
        CameraRow(r, offsetMs, state, use, onDownload = { library.download(r) }, onCancel = { library.cancelDownloads() })
        HorizontalDivider()
    }
    if (state.camera.size > limit) TextButton(onClick = { limit += PAGE }) { Text("Mostrar mais") }
}

@Composable
private fun CameraRow(
    r: GoProRecording, offsetMs: Long?, state: LibraryState, use: (List<PhoneVideo>) -> Unit, onDownload: () -> Unit, onCancel: () -> Unit,
) {
    val infos = r.files.map { state.info[it.path] }
    val duration = infos.map { it?.durationSec }.takeIf { null !in it }?.filterNotNull()?.sum()
    val first = infos.first()
    val details = listOfNotNull(
        duration?.let { formatClockDuration(it * 1000L) },
        if (first?.width != null && first.height != null) "${first.width}×${first.height}" else null,
        formatSize(r.size),
        if (r.files.size > 1) "${r.files.size} partes" else null,
    )
    // A câmera não diz o fuso: sem como medir a diferença, mostra a hora do relógio dela.
    val date = if (offsetMs != null) formatWhen(r.createdSec * 1000 + offsetMs, ZoneId.systemDefault()) else formatWhen(r.createdSec * 1000, ZoneOffset.UTC)
    val onPhone = remember(r, state.phone) { PhoneVideoMatch.match(r, state.phone) }
    val d = state.download?.takeIf { it.key == r.key }
    VideoRow(state.thumbs[r.key], r.files.first().name, date, details) {
        when {
            d != null -> {
                LinearProgressIndicator(progress = { d.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Text(
                    "${formatSize(d.doneBytes)} de ${formatSize(d.totalBytes)}" +
                        if (d.bytesPerSec > 0) " · ${formatSize(d.bytesPerSec)}/s · faltam ${formatClockDuration((d.totalBytes - d.doneBytes) * 1000 / d.bytesPerSec)}" else "",
                    color = Muted, fontSize = 13.sp,
                )
                TextButton(onClick = onCancel) { Text("Cancelar downloads") }
            }
            r.key in state.queue -> Text("Na fila para baixar", color = Amber, fontSize = 13.sp)
            onPhone != null -> {
                Text("Já está no celular", color = Green, fontSize = 13.sp)
                Button(onClick = { use(onPhone) }) { Text("Usar") }
            }
            else -> {
                val part = r.files.sumOf { state.partials[GoProHttp.partName(it)] ?: 0L }
                OutlinedButton(onClick = onDownload) {
                    Text(if (part > 0) "Continuar (já há ${formatSize(part)})" else "Baixar")
                }
            }
        }
    }
}

@Composable
private fun PhoneSection(graph: AppGraph, state: LibraryState, use: (List<PhoneVideo>) -> Unit) {
    val context = LocalContext.current
    var full by remember { mutableStateOf(PhoneGoProVideos.hasFullGallery(context)) }
    var any by remember { mutableStateOf(PhoneGoProVideos.canReadGallery(context)) }
    var limit by remember { mutableIntStateOf(PAGE) }
    var deleting by remember { mutableStateOf<PhoneRecording?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        full = PhoneGoProVideos.hasFullGallery(context)
        any = PhoneGoProVideos.canReadGallery(context)
        graph.library.refreshPhone()
    }

    SectionTitle("No celular")
    if (!full) {
        Text(
            if (any) "Você liberou só alguns vídeos da galeria." else "Para incluir os vídeos da galeria (exportados pelo Quik ou copiados por cabo), libere o acesso.",
            color = Muted, fontSize = 13.sp,
        )
        OutlinedButton(onClick = { ask.launch(PhoneGoProVideos.galleryPermissions()) }, modifier = Modifier.padding(vertical = 6.dp)) {
            Text("Liberar a galeria")
        }
    }
    if (state.phone.isEmpty()) Text("Nenhum vídeo da GoPro no celular.", color = Muted, fontSize = 13.sp)
    for (r in state.phone.take(limit)) {
        val first = r.parts.first()
        val details = listOfNotNull(
            formatClockDuration(r.durationMs),
            if (first.width > 0) "${first.width}×${first.height}" else null,
            formatSize(r.size),
            if (r.parts.size > 1) "${r.parts.size} partes" else null,
            if (r.downloaded) "baixado pelo BikeCam" else null,
        )
        VideoRow(state.thumbs[r.key], first.name, formatWhen(r.epochMs, ZoneId.systemDefault()), details) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { use(r.parts) }) { Text("Usar") }
                if (r.downloaded) TextButton(onClick = { deleting = r }) { Text("Apagar do celular") }
            }
        }
        HorizontalDivider()
    }
    if (state.phone.size > limit) TextButton(onClick = { limit += PAGE }) { Text("Mostrar mais") }

    val partial = state.partials.values.sum()
    if (partial > 0 && !state.downloading) {
        TextButton(onClick = { graph.library.deletePartials() }) { Text("Apagar downloads incompletos (${formatSize(partial)})") }
    }

    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Apagar do celular?") },
            text = { Text("${r.parts.first().name} (${formatSize(r.size)}) sai do celular. O original no cartão da GoPro não é alterado.") },
            confirmButton = { TextButton(onClick = { graph.library.deleteDownloaded(r); deleting = null }) { Text("Apagar") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun VideoRow(thumb: Bitmap?, name: String, date: String, details: List<String>, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.width(136.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Color(0xFF263238)),
        ) {
            if (thumb != null) Image(thumb.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f)) {
            Text(date, fontSize = 16.sp)
            Text(name, color = Muted, fontSize = 13.sp)
            Text(details.joinToString(" · "), color = Muted, fontSize = 13.sp)
            actions()
        }
    }
}

private fun formatWhen(epochMs: Long, zone: ZoneId): String =
    if (epochMs <= 0) "Sem data" else DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.US).format(Instant.ofEpochMilli(epochMs).atZone(zone))

private fun formatClockDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private fun formatSize(bytes: Long): String =
    if (bytes >= 1_000_000_000) String.format(Locale.forLanguageTag("pt-BR"), "%.1f GB", bytes / 1e9) else "${bytes / 1_000_000} MB"

private const val PAGE = 25
