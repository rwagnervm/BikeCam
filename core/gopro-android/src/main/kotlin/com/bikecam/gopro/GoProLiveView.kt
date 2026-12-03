package com.bikecam.gopro

import android.content.Context
import android.net.Network
import android.util.Log
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

sealed interface LiveViewState {
    data object Off : LiveViewState
    /** [step] = o que está sendo feito agora, para a tela. */
    data class Starting(val step: String) : LiveViewState
    data object Live : LiveViewState
    data class Failed(val message: String) : LiveViewState
}

/**
 * Prévia ao vivo da GoPro na tela do celular. Até a HERO11 a câmera não grava com a prévia ligada,
 * então ela é desligada ao iniciar a gravação (a Open GoPro só garante as duas juntas da HERO12 em
 * diante). O controle continua pelo Bluetooth; só a imagem vem pelo Wi-Fi da câmera ([GoProWifi]): pede o
 * stream por HTTP e toca o MPEG-TS que chega por UDP na porta 8554.
 * Gasta bateria das duas pontas, por isso é um botão liga/desliga.
 */
@OptIn(UnstableApi::class)
class GoProLiveView(
    private val context: Context,
    private val wifi: GoProWifi,
    private val scope: CoroutineScope,
    /** Libera o Wi-Fi da câmera de quem não estiver precisando dele. */
    private val beforeStart: suspend () -> Unit = {},
) {

    private val _state = MutableStateFlow<LiveViewState>(LiveViewState.Off)
    val state: StateFlow<LiveViewState> = _state.asStateFlow()

    private var network: Network? = null
    private var player: ExoPlayer? = null
    private var surface: SurfaceView? = null
    private var job: Job? = null

    val supported: Boolean get() = wifi.supported

    fun toggle() = if (_state.value == LiveViewState.Off || _state.value is LiveViewState.Failed) start() else stop()

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "liveview falhou", e)
                fail("Liveview: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun run() {
        _state.value = LiveViewState.Starting("preparando…")
        beforeStart()
        val net = wifi.acquire(
            GoProWifi.Owner.LIVE_VIEW,
            onStep = { _state.value = LiveViewState.Starting(it) },
            onLost = { scope.launch { fail("Wi-Fi da GoPro caiu", networkUp = false) } },
        )
        network = net

        _state.value = LiveViewState.Starting("pedindo a imagem…")
        // A câmera às vezes demora alguns segundos para atender depois que a rede sobe.
        // Um stream esquecido aberto faz a câmera recusar o "start"; por isso o "stop" antes de repetir.
        var error: String? = null
        for (attempt in 1..5) {
            error = http(net, GoProProtocol.PATH_STREAM_START)
            if (error == null) break
            http(net, GoProProtocol.PATH_STREAM_STOP)
            delay(1_000L)
        }
        if (error != null) return fail("A GoPro não iniciou a prévia ($error)")

        startPlayer(net)
        _state.value = LiveViewState.Live
    }

    private suspend fun fail(message: String, networkUp: Boolean = true) {
        teardown(sendStop = networkUp)
        _state.value = LiveViewState.Failed(message)
    }

    /** GET na câmera pela rede dela. Devolve null se deu certo, ou o motivo da falha. */
    private suspend fun http(net: Network, path: String): String? = withContext(Dispatchers.IO) {
        try {
            val url = URL("http://${GoProProtocol.WIFI_HOST}:${GoProProtocol.HTTP_PORT}$path")
            val conn = net.openConnection(url) as HttpURLConnection
            conn.connectTimeout = 3_000
            conn.readTimeout = 3_000
            try {
                val code = conn.responseCode
                Log.i(TAG, "HTTP $path: $code")
                if (code == 200) null else "HTTP $code"
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTTP $path falhou", e)
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun startPlayer(net: Network) {
        val extractors = ExtractorsFactory {
            arrayOf(
                TsExtractor(
                    TsExtractor.MODE_SINGLE_PMT,
                    TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
                    SubtitleParser.Factory.UNSUPPORTED,
                    TimestampAdjuster(0),
                    VideoOnlyReaders,
                    TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
                ),
            )
        }
        val udp = DataSource.Factory { GoProUdpDataSource(net, UDP_TIMEOUT_MS) }
        val source = ProgressiveMediaSource.Factory(udp, extractors)
            .createMediaSource(MediaItem.fromUri("udp://0.0.0.0:${GoProProtocol.PREVIEW_UDP_PORT}"))
        // Buffer mínimo: na prévia importa o atraso, não a fluidez.
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(300, 1_000, 100, 100).build()
        val p = ExoPlayer.Builder(context).setLoadControl(load).build()
        p.volume = 0f
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { Log.i(TAG, "primeiro quadro na tela") }
            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "player: ${error.errorCodeName}", error)
                scope.launch { fail("A imagem da GoPro não está chegando (${error.errorCodeName})") }
            }
        })
        p.setMediaSource(source)
        surface?.let { p.setVideoSurfaceView(it) }
        p.playWhenReady = true
        p.prepare()
        player = p
    }

    /** A tela entrega (ou tira, com null) a superfície onde a prévia é desenhada. */
    fun attach(view: SurfaceView?) {
        val old = surface
        surface = view
        player?.let { p ->
            if (old != null && old !== view) p.clearVideoSurfaceView(old)
            if (view != null) p.setVideoSurfaceView(view)
        }
    }

    fun stop() {
        scope.launch { stopAndWait() }
    }

    /** Desliga a prévia e espera a câmera liberar o Wi-Fi (antes de gravar, nas HERO11 e anteriores). */
    suspend fun stopAndWait() {
        job?.cancel()
        job = null
        if (_state.value == LiveViewState.Off) return
        _state.value = LiveViewState.Starting("desligando…")
        teardown(sendStop = true)
        _state.value = LiveViewState.Off
    }

    private suspend fun teardown(sendStop: Boolean) {
        player?.release()
        player = null
        val net = network
        network = null
        if (sendStop && net != null) http(net, GoProProtocol.PATH_STREAM_STOP)
        wifi.release(GoProWifi.Owner.LIVE_VIEW)
    }

    /**
     * Só o vídeo do MPEG-TS. Além do áudio, a GoPro declara duas faixas de dados com os tipos 0x80 e
     * 0x81, que o ExoPlayer toma por vídeo DC2 e áudio AC-3: ele espera para sempre pelo formato delas
     * e a imagem nunca aparece. Sem o áudio, ele também não segura o relógio da prévia.
     */
    private object VideoOnlyReaders : TsPayloadReader.Factory {
        private val default = DefaultTsPayloadReaderFactory()
        override fun createInitialPayloadReaders() = default.createInitialPayloadReaders()
        override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? =
            if (streamType == TsExtractor.TS_STREAM_TYPE_H264 || streamType == TsExtractor.TS_STREAM_TYPE_H265) {
                default.createPayloadReader(streamType, esInfo)
            } else {
                null
            }
    }

    private companion object {
        const val TAG = "BikeCam.LiveView"
        const val UDP_TIMEOUT_MS = 10_000
    }
}
