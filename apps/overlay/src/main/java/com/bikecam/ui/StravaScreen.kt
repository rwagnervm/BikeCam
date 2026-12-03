package com.bikecam.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bikecam.AppGraph
import com.bikecam.strava.StravaActivity
import com.bikecam.strava.StravaClient
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Amber = Color(0xFFFFC107)
private val Green = Color(0xFF81C784)
private val Red = Color(0xFFFF5252)
private val Muted = Color(0xFFB0BEC5)
private val StravaOrange = Color(0xFFFC5200)

/** Conectar ao Strava e escolher o passeio cuja trilha vai para o “Vídeo com HUD”. */
@Composable
fun StravaScreen(graph: AppGraph, onBack: () -> Unit) {
    val strava = graph.strava
    val state by strava.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    PageScaffold("Strava", onBack) {
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        state.error?.let { Text(it, color = Red, modifier = Modifier.padding(vertical = 6.dp)) }
        when {
            !state.configured -> AppSetup(strava)
            !state.connected -> {
                Text("Abre o login do Strava; o BikeCam só lê as suas atividades.", Modifier.padding(vertical = 8.dp))
                Button(onClick = {
                    try {
                        context.startActivity(strava.loginIntent())
                    } catch (_: ActivityNotFoundException) {
                        // Sem navegador instalado não há como autorizar.
                    }
                }, enabled = !state.busy) { Text("Conectar com o Strava") }
                if (state.ownApp) TextButton(onClick = { scope.launch { strava.forgetApp() } }) { Text("Trocar Client ID/Secret") }
            }
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Conectado" + (state.athlete?.let { " como $it" } ?: ""), color = Green, modifier = Modifier.padding(top = 14.dp))
                    TextButton(onClick = { scope.launch { strava.disconnect() } }) { Text("Desconectar") }
                }
                ActivityList(graph, onBack)
            }
        }
    }
}

@Composable
private fun AppSetup(strava: StravaClient) {
    val context = LocalContext.current
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    SectionTitle("Configurar uma vez")
    Text(
        "O Strava exige um “app de API” (e assinatura ativa). Crie o seu na página abaixo com qualquer nome e site, " +
            "e em “Authorization Callback Domain” escreva localhost. Depois copie o Client ID e o Client Secret para cá.",
        fontSize = 14.sp,
    )
    OutlinedButton(onClick = { openUrl(context, "https://www.strava.com/settings/api") }, modifier = Modifier.padding(vertical = 8.dp)) {
        Text("Abrir strava.com/settings/api")
    }
    OutlinedTextField(
        value = id, onValueChange = { id = it }, label = { Text("Client ID") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    OutlinedTextField(
        value = secret, onValueChange = { secret = it }, label = { Text("Client Secret") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    Text("Ficam cifrados só neste celular.", color = Muted, fontSize = 12.sp)
    Button(onClick = { strava.saveApp(id, secret) }, modifier = Modifier.padding(top = 8.dp)) { Text("Salvar") }
}

@Composable
private fun ActivityList(graph: AppGraph, onBack: () -> Unit) {
    val session = graph.render
    val scope = rememberCoroutineScope()
    // Palpites do início do vídeo já escolhido: com eles, a lista começa pelos passeios daquele dia.
    val videoTimes = session.video?.candidates?.map { it.epochMs }.orEmpty()
    var nearVideo by remember { mutableStateOf(videoTimes.isNotEmpty()) }
    var page by remember { mutableIntStateOf(1) }
    var list by remember { mutableStateOf<List<StravaActivity>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(nearVideo, page) {
        val after = videoTimes.minOrNull()?.let { it / 1000 - DAY_SEC }.takeIf { nearVideo }
        val before = videoTimes.maxOrNull()?.let { it / 1000 + DAY_SEC }.takeIf { nearVideo }
        val found = graph.strava.activities(page, after, before)
        if (found != null) {
            list = if (page == 1) found else list + found
            loaded = true
        }
    }

    if (videoTimes.isNotEmpty()) {
        TextButton(onClick = { nearVideo = !nearVideo; page = 1; list = emptyList(); loaded = false }) {
            Text(if (nearVideo) "Mostrar todos os passeios recentes" else "Mostrar só perto da data do vídeo")
        }
    }
    if (loaded && list.isEmpty()) {
        Text(if (nearVideo) "Nenhum passeio com GPS perto da data do vídeo." else "Nenhum passeio com GPS.", color = Muted)
    }
    for (a in list.sortedByDescending { it.coversAny(videoTimes) }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = session.busy == null) {
                    // No escopo do app: continua se a tela for recriada no meio.
                    graph.scope.launch { session.loadStrava(a) { graph.strava.samples(a) } }
                    onBack()
                }
                .padding(vertical = 10.dp),
        ) {
            Text(a.name, fontSize = 16.sp)
            Text(
                String.format(Locale.forLanguageTag("pt-BR"), "%s · %s · %.1f km", a.sport, dateTime(a.startEpochMs), a.distanceM / 1000),
                color = Muted, fontSize = 13.sp,
            )
            if (a.coversAny(videoTimes)) Text("Cobre o horário do vídeo", color = Amber, fontSize = 13.sp)
        }
        HorizontalDivider()
    }
    if (!nearVideo && loaded) {
        OutlinedButton(onClick = { page++ }, modifier = Modifier.padding(top = 8.dp)) { Text("Mais antigos") }
    }
}

/** Link que as regras do Strava pedem junto dos dados vindos de lá. */
@Composable
fun StravaLink(activityId: Long) {
    val context = LocalContext.current
    Text(
        "Ver no Strava",
        color = StravaOrange,
        fontSize = 13.sp,
        modifier = Modifier.clickable { openUrl(context, "https://www.strava.com/activities/$activityId") }.padding(vertical = 4.dp),
    )
}

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun dateTime(epochMs: Long): String =
    DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.US).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

private const val DAY_SEC = 86_400L
