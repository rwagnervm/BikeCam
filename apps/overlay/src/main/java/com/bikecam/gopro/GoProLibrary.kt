package com.bikecam.gopro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Network
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.bikecam.settings.SettingsStore
import com.bikecam.telemetry.ble.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

sealed interface LibraryLink {
    data object Off : LibraryLink
    data class Connecting(val step: String) : LibraryLink
    data object Online : LibraryLink
    data class Failed(val message: String) : LibraryLink
}

/** Andamento do download da gravação [key]. */
data class LibraryDownload(val key: String, val name: String, val doneBytes: Long, val totalBytes: Long, val bytesPerSec: Long) {
    val fraction: Float get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

data class LibraryState(
    val link: LibraryLink = LibraryLink.Off,
    /** Gravações no cartão da câmera (da última leitura). */
    val camera: List<GoProRecording> = emptyList(),
    val phone: List<PhoneRecording> = emptyList(),
    val info: Map<String, GoProInfo> = emptyMap(),
    /** Miniaturas, por [GoProRecording.key] ou [PhoneRecording.key]. */
    val thumbs: Map<String, Bitmap> = emptyMap(),
    val download: LibraryDownload? = null,
    /** Gravações esperando a vez de baixar. */
    val queue: List<String> = emptyList(),
    /** Pedaços de downloads interrompidos: nome do arquivo `.part` → bytes. */
    val partials: Map<String, Long> = emptyMap(),
    val error: String? = null,
) {
    val downloading: Boolean get() = download != null || queue.isNotEmpty()
}

/**
 * Vídeos da GoPro: lista os do cartão da câmera (pelo Wi-Fi dela) e os que já estão no celular, e baixa as
 * gravações em segundo plano ([GoProDownloadService]) para o “Vídeo com HUD”. Use na thread principal.
 */
class GoProLibrary(
    private val context: Context,
    private val goPro: GoProController,
    private val wifi: GoProWifi,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    @Volatile private var http: GoProHttp? = null
    private var network: Network? = null
    @Volatile private var turboOn = false
    private var downloadGeneration = 0
    private var connectJob: Job? = null
    private var detailsJob: Job? = null
    private var phoneJob: Job? = null
    private var downloadJob: Job? = null
    private var closeJob: Job? = null
    private var screenOpen = false

    val supported: Boolean get() = wifi.supported

    /** Usando a câmera: o Bluetooth dela não deve ser solto agora. */
    val active: Boolean get() = screenOpen || _state.value.downloading || _state.value.link !is LibraryLink.Off

    // ---------------- Tela ----------------

    fun onScreenOpened() {
        screenOpen = true
        closeJob?.cancel()
        refreshPhone()
    }

    /** Sem a tela e sem download, o Wi-Fi da câmera é desligado (a folga cobre a recriação da Activity). */
    fun onScreenClosed() {
        screenOpen = false
        closeJob?.cancel()
        closeJob = scope.launch {
            delay(CLOSE_DELAY_MS)
            if (!_state.value.downloading) disconnect()
        }
    }

    /** Relê os vídeos do celular (baixados e, com permissão, os da galeria). */
    fun refreshPhone() {
        phoneJob?.cancel()
        phoneJob = scope.launch {
            val phone = withContext(Dispatchers.IO) { runCatching { PhoneGoProVideos.list(context) }.getOrDefault(emptyList()) }
            val partials = withContext(Dispatchers.IO) { PhoneGoProVideos.partials(context).associate { it.name to it.length() } }
            _state.update { it.copy(phone = phone, partials = partials) }
            for (r in phone) {
                if (r.key in _state.value.thumbs) continue
                val bmp = withContext(Dispatchers.IO) { PhoneGoProVideos.thumbnail(context, r.parts.first()) } ?: continue
                _state.update { it.copy(thumbs = it.thumbs + (r.key to bmp)) }
            }
        }
    }

    /** Apaga do celular uma gravação baixada pelo app (a da câmera não é tocada). */
    fun deleteDownloaded(r: PhoneRecording) {
        scope.launch {
            withContext(Dispatchers.IO) { r.parts.forEach { it.file?.delete() } }
            refreshPhone()
        }
    }

    /** Apaga os pedaços de downloads interrompidos. */
    fun deletePartials() {
        if (_state.value.downloading) return
        scope.launch {
            withContext(Dispatchers.IO) { PhoneGoProVideos.partials(context).forEach { it.delete() } }
            refreshPhone()
        }
    }

    // ---------------- Câmera ----------------

    /** Conecta ao Wi-Fi da câmera (se preciso) e lê a lista de vídeos. */
    fun connect() {
        if (connectJob?.isActive == true || _state.value.downloading) return
        connectJob = scope.launch {
            try {
                ensureOnline()
                loadCameraList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "lista de vídeos", e)
                fail(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun ensureOnline(): GoProHttp {
        http?.let { return it }
        network?.let { net -> return client(net).also { http = it } } // depois de um cancelamento, a rede continua
        step("procurando a GoPro pelo Bluetooth…")
        val device = settings.settings.first().goPro ?: throw IOException("Nenhuma GoPro pareada: escolha uma em Ajustes → GoPro")
        goPro.use(device)
        withTimeoutOrNull(BLE_TIMEOUT_MS) { goPro.state.first { it.link == LinkState.CONNECTED } }
            ?: throw IOException("A GoPro não respondeu pelo Bluetooth. Ligue a câmera e deixe-a perto")
        if (goPro.state.value.encoding) throw IOException("A GoPro está gravando: pare a gravação para ver os vídeos")
        goPro.keepConnected = true
        val net = wifi.acquire(GoProWifi.Owner.LIBRARY, ::step, onLost = { scope.launch { onWifiLost() } })
        network = net
        step("lendo os vídeos…")
        return client(net).also { http = it }
    }

    private fun client(net: Network) = GoProHttp({ net.openConnection(it) })

    private suspend fun loadCameraList() {
        val h = http ?: return
        var last: Exception? = null
        // A câmera às vezes demora alguns segundos para atender depois que a rede sobe.
        for (attempt in 1..LIST_ATTEMPTS) {
            try {
                val recs = withContext(Dispatchers.IO) { GoProMedia.recordings(h.list()) }
                _state.update { it.copy(link = LibraryLink.Online, camera = recs, error = null) }
                loadDetails()
                return
            } catch (e: IOException) {
                last = e
                delay(1_500L)
            }
        }
        throw last ?: IOException("A GoPro não devolveu a lista de vídeos")
    }

    /** Miniatura e duração de cada gravação, uma de cada vez e só sem download (a câmera atende devagar). */
    private fun loadDetails() {
        detailsJob?.cancel()
        detailsJob = scope.launch {
            for (r in _state.value.camera) {
                val h = http ?: return@launch
                for (f in r.files) {
                    if (f.path in _state.value.info) continue
                    val info = withContext(Dispatchers.IO) { runCatching { h.info(f.path) }.getOrNull() } ?: continue
                    _state.update { it.copy(info = it.info + (f.path to info)) }
                }
                if (r.key !in _state.value.thumbs) {
                    val rotation = _state.value.info[r.key]?.rotation ?: 0
                    val bmp = withContext(Dispatchers.IO) { runCatching { upright(h.thumbnail(r.key), rotation) }.getOrNull() }
                    if (bmp != null) _state.update { it.copy(thumbs = it.thumbs + (r.key to bmp)) }
                }
            }
        }
    }

    /** A miniatura vem como o sensor gravou; com a câmera de cabeça para baixo, por exemplo, precisa girar. */
    private fun upright(jpeg: ByteArray, rotation: Int): Bitmap? {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        if (rotation % 360 == 0) return bmp
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    private suspend fun onWifiLost() {
        if (network == null) return
        turboOn = false
        fail("O Wi-Fi da GoPro caiu. O que já foi baixado será aproveitado")
    }

    private fun step(s: String) = _state.update { it.copy(link = LibraryLink.Connecting(s), error = null) }

    private suspend fun fail(message: String) {
        releaseCamera()
        _state.update { it.copy(link = LibraryLink.Failed(message)) }
    }

    private suspend fun releaseCamera() {
        detailsJob?.cancel()
        http?.abort()
        http = null
        turboOff()
        network = null
        wifi.release(GoProWifi.Owner.LIBRARY)
        goPro.keepConnected = false
        // Com o celular como câmera, o Bluetooth da GoPro só foi ligado por causa desta tela.
        goPro.use(null)
    }

    private suspend fun turboOff() {
        if (!turboOn) return
        turboOn = false
        val net = network ?: return
        withContext(Dispatchers.IO) { client(net).turbo(false) }
    }

    /** Solta a câmera. Um download em andamento é interrompido (continua de onde parou depois). */
    private suspend fun disconnect() {
        connectJob?.cancelAndJoin()
        if (network == null && _state.value.link is LibraryLink.Off) return
        releaseCamera()
        _state.update { it.copy(link = LibraryLink.Off) }
    }

    /** Para tudo e espera a câmera ficar livre (antes de gravar ou de abrir a prévia). */
    suspend fun stopAndWait() {
        cancelDownloads()
        downloadJob?.cancelAndJoin()
        disconnect()
    }

    // ---------------- Download ----------------

    /** Põe a gravação na fila e conecta à câmera se preciso. */
    fun download(r: GoProRecording) {
        val s = _state.value
        if (s.download?.key == r.key || r.key in s.queue) return
        _state.update { it.copy(queue = it.queue + r.key, error = null) }
        if (downloadJob?.isActive == true) return
        GoProDownloadService.start(context)
        val previous = downloadJob
        val generation = ++downloadGeneration
        downloadJob = scope.launch {
            previous?.join() // um recém-cancelado ainda pode estar fechando o arquivo
            connectJob?.join()
            runQueue(generation)
        }
    }

    fun cancelDownloads() {
        _state.update { it.copy(queue = emptyList()) }
        if (_state.value.download == null && downloadJob?.isActive != true) return
        downloadJob?.cancel()
        http?.abort()
        // O cliente abortado não serve mais; a rede continua a mesma.
        http = null
    }

    private suspend fun runQueue(generation: Int) {
        try {
            while (true) {
                val key = _state.value.queue.firstOrNull() ?: break
                val rec = _state.value.camera.firstOrNull { it.key == key }
                if (rec != null) downloadOne(rec)
                _state.update { it.copy(queue = it.queue - key, download = null) }
            }
        } catch (e: CancellationException) {
            if (generation == downloadGeneration) {
                _state.update { it.copy(error = "Download interrompido; o que já foi baixado será aproveitado") }
            }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download", e)
            _state.update { it.copy(error = "Download: ${e.message ?: e.javaClass.simpleName}") }
        } finally {
            if (generation == downloadGeneration) afterQueue()
        }
        if (http != null && screenOpen) loadDetails()
    }

    private fun afterQueue() {
        _state.update { it.copy(queue = emptyList(), download = null) }
        refreshPhone()
        scope.launch {
            turboOff()
            // Falhou ou foi cancelado antes de a rede subir: não deixa a câmera presa.
            if (network == null && _state.value.link is LibraryLink.Connecting) {
                releaseCamera()
                _state.update { it.copy(link = LibraryLink.Off) }
            }
        }
        if (!screenOpen) onScreenClosed()
    }

    private suspend fun downloadOne(rec: GoProRecording) {
        val targets = rec.files.map { it to PhoneGoProVideos.target(context, it) }
        fun have(f: GoProFile, t: File) = if (t.length() == f.size) f.size else GoProHttp.partFile(t, f).length().coerceAtMost(f.size)
        val missing = targets.sumOf { (f, t) -> f.size - have(f, t) }
        val root = PhoneGoProVideos.folder(context).apply { mkdirs() }
        val free = StatFs(root.absolutePath).availableBytes
        if (missing + SPACE_MARGIN > free) {
            throw IOException("faltam ${(missing + SPACE_MARGIN - free) / 1_000_000} MB livres no celular")
        }
        detailsJob?.cancel()
        val progress = Progress(rec, targets.sumOf { (f, t) -> have(f, t) })
        progress.publish(progress.start)
        var before = 0L
        for ((f, t) in targets) {
            if (t.length() != f.size) fetch(f, t) { progress.report(before + it) }
            before += f.size
        }
    }

    /** Um arquivo, com algumas tentativas: o Wi-Fi da câmera engasga em arquivos grandes. */
    private suspend fun fetch(f: GoProFile, target: File, onBytes: (Long) -> Unit) {
        var last: IOException? = null
        for (attempt in 1..DOWNLOAD_ATTEMPTS) {
            val h = ensureOnline()
            if (_state.value.link != LibraryLink.Online) _state.update { it.copy(link = LibraryLink.Online) }
            try {
                withContext(Dispatchers.IO) {
                    if (!turboOn) { turboOn = true; h.turbo(true) }
                    h.download(f, target, onBytes)
                }
                return
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive() // cancelado: o erro é só a conexão fechada por nós
                last = e
                if (http !== h) throw e // a rede caiu ou foi cancelado: não adianta repetir
                delay(2_000L)
            }
        }
        throw last ?: IOException("falhou")
    }

    /** Progresso publicado no máximo algumas vezes por segundo, com a velocidade média deste download. */
    private inner class Progress(private val rec: GoProRecording, val start: Long) {
        private val startedAt = SystemClock.elapsedRealtime()
        private var lastAt = 0L

        fun report(done: Long) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastAt < 400L) return
            lastAt = now
            publish(done)
        }

        fun publish(done: Long) {
            val ms = SystemClock.elapsedRealtime() - startedAt
            val speed = if (ms > 1_000) (done - start).coerceAtLeast(0) * 1000 / ms else 0L
            _state.update { s ->
                // Um aviso atrasado da thread de rede não pode ressuscitar um download já cancelado.
                if (rec.key in s.queue) s.copy(download = LibraryDownload(rec.key, rec.files.first().name, done, rec.size, speed)) else s
            }
        }
    }

    private companion object {
        const val TAG = "BikeCam.Library"
        const val BLE_TIMEOUT_MS = 25_000L
        const val LIST_ATTEMPTS = 5
        const val DOWNLOAD_ATTEMPTS = 4
        const val CLOSE_DELAY_MS = 5_000L
        const val SPACE_MARGIN = 300_000_000L
    }
}
