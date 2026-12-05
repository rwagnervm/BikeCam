package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudPreset
import com.bikecam.hud.HudRect
import com.bikecam.hud.HudTheme
import com.bikecam.hud.HudWidget
import com.bikecam.hud.MapBackground
import com.bikecam.hud.TileSource
import com.bikecam.hud.WidgetPlacement
import com.bikecam.importer.ActivityReader
import com.bikecam.render.GoProChapters
import com.bikecam.render.GoProMotion
import com.bikecam.render.GyroSync
import com.bikecam.render.Mp4Metadata
import com.bikecam.render.RideTimeline
import com.bikecam.render.StartCandidate
import com.bikecam.render.SyncMath
import com.bikecam.render.VideoStartCandidates
import com.bikecam.settings.MountOrientation
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Uma gravação: um arquivo, ou os capítulos de uma gravação da GoPro (`GX01…`, `GX02…`), em ordem. */
class Recording(val name: String, val chapters: List<File>) {
    val probe: VideoProbe by lazy { HudVideoRender.probe(chapters) }
    val chapterDurationsMs: List<Long> by lazy { chapters.map { Ffmpeg.probe(it).durationMs } }
    val orientation: MountOrientation
        get() = if (probe.displayHeight > probe.displayWidth) MountOrientation.PORTRAIT else MountOrientation.LANDSCAPE

    fun candidates(zone: ZoneId): List<StartCandidate> {
        val info = runCatching { FileChannel.open(chapters.first().toPath(), StandardOpenOption.READ).use { Mp4Metadata.read(it) } }.getOrNull()
        return VideoStartCandidates.from(info, chapters.first().name, zone)
    }
}

class Track(val name: String, val format: String, val timeline: RideTimeline)

/**
 * O que a página está montando: gravação, trilha, sincronia, layout e mapa. Uma pessoa por vez (é um
 * programa local), então é um estado só, protegido por `synchronized`.
 */
class Workspace(val videosDir: File, val outDir: File, val dataDir: File, private val mapTilerKey: String?) {
    val zone: ZoneId = ZoneId.systemDefault()

    var recording: Recording? = null
        private set
    var track: Track? = null
        private set
    var candidates: List<StartCandidate> = emptyList()
        private set
    var candidateIndex = 0
        private set

    /** Ajuste fino somado ao palpite escolhido (+ = o vídeo começou mais tarde). */
    var adjustMs = 0L
        private set

    var preset: HudPreset = HudPreset.COLUMN
        private set
    var theme: HudTheme? = null
        private set

    /**
     * Layout editado na página ou importado do app (JSON); quando presente, vale no lugar do modelo.
     * Escolher outro modelo descarta as mudanças.
     */
    var editedLayout: HudLayout? = null
        private set
    var mapBackground: MapBackground = MapBackground.STREETS
        private set

    val satelliteAvailable: Boolean get() = !mapTilerKey.isNullOrBlank()
    private val tileCaches = HashMap<MapBackground, TileSource?>()

    /** Hora do primeiro quadro, com o ajuste; sem palpite, o início da trilha. */
    val startEpochMs: Long?
        get() = candidates.getOrNull(candidateIndex)?.epochMs?.plus(adjustMs) ?: track?.timeline?.startEpochMs?.plus(adjustMs)

    // ---------------- Arquivos ----------------

    data class Listing(val recordings: List<List<String>>, val tracks: List<String>)

    /** Vídeos (agrupados por gravação da GoPro) e trilhas na pasta de entrada, até 3 níveis abaixo. */
    fun list(): Listing {
        val root = videosDir.canonicalFile
        val files = root.walkTopDown().maxDepth(4).filter { it.isFile && !it.name.startsWith(".") }.toList()
        fun rel(f: File) = f.canonicalFile.relativeTo(root).path.replace(File.separatorChar, '/')
        val videos = files.filter { it.extension.lowercase() in VIDEO_EXT }.sortedBy { rel(it) }
        val tracks = files.filter { it.extension.lowercase() in TRACK_EXT }.sortedByDescending { it.lastModified() }
        val recordings = videos.groupBy { it.parentFile }.values.flatMap { inDir ->
            val byName = inDir.associateBy { it.name }
            GoProChapters.group(inDir.map { it.name }).map { group -> group.map { rel(byName.getValue(it)) } }
        }
        val uploaded = uploadDir.listFiles { f -> f.isFile && f.extension.lowercase() in TRACK_EXT }.orEmpty()
            .sortedByDescending { it.lastModified() }.map { UPLOADED + it.name }
        return Listing(recordings, uploaded + tracks.map(::rel))
    }

    /** Arquivo da pasta de entrada; recusa caminhos que saiam dela. */
    fun input(relative: String): File {
        val root = videosDir.canonicalFile
        val f = File(root, relative).canonicalFile
        require(f.path.startsWith(root.path + File.separator) && f.isFile) { "Arquivo fora da pasta de vídeos: $relative" }
        return f
    }

    @Synchronized
    fun chooseRecording(chapters: List<String>) {
        val files = chapters.map(::input)
        val r = Recording(files.first().nameWithoutExtension, files)
        r.probe // falha aqui, e não na prévia, se o FFmpeg não ler o arquivo
        recording = r
        candidates = r.candidates(zone)
        candidateIndex = 0
        adjustMs = 0
    }

    @Synchronized
    fun chooseTrack(relative: String) = loadTrack(if (relative.startsWith(UPLOADED)) uploaded(relative.removePrefix(UPLOADED)) else input(relative))

    private val uploadDir: File get() = File(dataDir, "trilhas")

    private fun uploaded(name: String): File {
        val f = File(uploadDir, name).canonicalFile
        require(f.parentFile == uploadDir.canonicalFile && f.isFile) { "Trilha enviada não encontrada: $name" }
        return f
    }

    /** Trilha enviada pela página (arquivo que não está na pasta de vídeos). */
    @Synchronized
    fun uploadTrack(name: String, bytes: ByteArray) {
        val safe = name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._ -]"), "_").take(120)
        val dir = uploadDir.apply { mkdirs() }
        val f = File(dir, safe.ifBlank { "trilha" })
        f.writeBytes(bytes)
        loadTrack(f)
    }

    /** Trilha que não vem de arquivo (Strava): fica só na memória. */
    @Synchronized
    fun useTrack(name: String, format: String, samples: List<com.bikecam.importer.ActivitySample>) {
        track = Track(name, format, RideTimeline.from(samples))
    }

    private fun loadTrack(f: File) {
        val data = f.inputStream().use { ActivityReader.read(it) }
        track = Track(f.name, data.format.toString(), RideTimeline.from(data.samples))
    }

    // ---------------- Sincronia ----------------

    @Synchronized
    fun setSync(candidate: Int, adjust: Long) {
        candidateIndex = candidate.coerceIn(0, (candidates.size - 1).coerceAtLeast(0))
        adjustMs = adjust
    }

    /** O usuário leu [text] num relógio que aparece no quadro em [positionMs] (hora local). */
    @Synchronized
    fun syncByClock(text: String, positionMs: Long): Boolean {
        val clock = SyncMath.parseClock(text) ?: return false
        val base = candidates.getOrNull(candidateIndex)?.epochMs ?: track?.timeline?.startEpochMs ?: return false
        val start = SyncMath.startFromVisibleClock(clock, positionMs, startEpochMs ?: base, zone)
        adjustMs = start - base
        return true
    }

    /** Compara as curvas do giroscópio da GoPro com o rumo da trilha (a mesma conta do celular). */
    fun syncByGyro(): String {
        val r = synchronized(this) { recording } ?: return "Escolha o vídeo primeiro."
        val positions = synchronized(this) { track }?.timeline?.positions() ?: return "A trilha não tem posição."
        val base = synchronized(this) { candidates.getOrNull(candidateIndex)?.epochMs } ?: return "O vídeo não tem hora de início."
        val streams = r.chapters.map { FileChannel.open(it.toPath(), StandardOpenOption.READ) }
        val yaw = try {
            GoProMotion.read(streams.zip(r.chapterDurationsMs).map { (ch, d) -> ch to d / 1000.0 })
        } finally {
            streams.forEach { runCatching { it.close() } }
        }
        val res = yaw?.let { GyroSync.estimate(it, positions, base) }
        return synchronized(this) {
            when {
                yaw == null -> "Este vídeo não tem os dados de giroscópio da GoPro."
                res == null -> "Não dá para sincronizar sozinho: o vídeo é curto (menos de 40 s), quase sem curvas ou fora da trilha."
                res.confidence == GyroSync.Confidence.NONE -> "As curvas não bastaram para ter certeza; ajuste à mão."
                else -> {
                    adjustMs = res.offsetMs
                    if (res.confidence == GyroSync.Confidence.RELIABLE) {
                        "Sincronizado pelas curvas do giroscópio (precisão de ~1 s)."
                    } else {
                        "Ajuste provável pelas curvas, mas com poucas para comparar: confira na prévia."
                    }
                }
            }
        }
    }

    // ---------------- Layout e mapa ----------------

    @Synchronized
    fun setLayout(preset: HudPreset, theme: HudTheme?, map: MapBackground) {
        if (preset != this.preset) editedLayout = null
        this.preset = preset
        this.theme = theme
        this.mapBackground = if (map == MapBackground.SATELLITE && !satelliteAvailable) MapBackground.STREETS else map
    }

    /** Layout exportado pelo app (JSON); passa a ser o layout editado. */
    @Synchronized
    fun importLayout(json: String) {
        editedLayout = requireNotNull(HudLayout.fromJson(json, presetLayout())) { "Layout inválido" }
    }

    /** Layout mudado no editor da página (null volta ao modelo). */
    @Synchronized
    fun editLayout(layout: HudLayout?) {
        editedLayout = layout?.let { complete(it) }
    }

    private fun presetLayout(): HudLayout = complete(preset.render(recording?.orientation ?: MountOrientation.LANDSCAPE))

    /** Com todos os mostradores (os que o modelo não usa vêm desligados), para o editor poder ligá-los. */
    private fun complete(l: HudLayout): HudLayout {
        val all = HudLayout.defaultRender(recording?.orientation ?: MountOrientation.LANDSCAPE)
        val missing = HudWidget.entries.filter { w -> l[w] == null }.map { w ->
            all[w]?.copy(enabled = false) ?: WidgetPlacement(w, false, 0.5f, 0.5f)
        }
        return if (missing.isEmpty()) l else l.copy(placements = l.placements + missing)
    }

    /** Layout do vídeo: o editado ou o do modelo, com as cores escolhidas. */
    @Synchronized
    fun layout(): HudLayout {
        val l = editedLayout ?: presetLayout()
        return theme?.let { l.copy(theme = it) } ?: l
    }

    @Synchronized
    fun tiles(): TileSource? = tileCaches.getOrPut(mapBackground) {
        PcTileProvider.of(mapBackground, mapTilerKey)?.let { PcTileCache(File(dataDir, "mapas"), it) }
    }

    // ---------------- Prévia ----------------

    /**
     * Quadro do vídeo em [positionMs] (desde o início da gravação) com o HUD por cima, em JPEG com
     * [maxWidth] px de largura. O HUD é proporcional ao lado menor, então a prévia pequena mostra o
     * mesmo arranjo do vídeo final.
     */
    fun preview(positionMs: Long, maxWidth: Int): ByteArray {
        val (r, tl, start, layout, tiles) = synchronized(this) {
            PreviewInput(recording ?: error("Escolha o vídeo primeiro"), track?.timeline, startEpochMs, layout(), tiles())
        }
        val pos = positionMs.coerceIn(0, (r.probe.durationMs - 1).coerceAtLeast(0))
        val w = maxWidth.coerceIn(160, 1920).let { it - it % 2 }
        val h = (w.toLong() * r.probe.displayHeight / r.probe.displayWidth).toInt().let { it - it % 2 }
        val frame = grabFrame(r, pos, w)
        val surface = Surface.makeRasterN32Premul(w, h)
        val c = surface.canvas
        c.clear(0xFF000000.toInt())
        frame?.let { c.drawImageRect(it, Rect.makeWH(w.toFloat(), h.toFloat())) }
        if (tl != null && start != null) {
            SkiaHudRenderer(tiles).draw(c, w.toFloat(), h.toFloat(), tl.snapshotAt(start + pos), layout, waitForTilesMs = 3_000)
        }
        return checkNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 85)) { "falha ao gerar a prévia" }.bytes
    }

    /**
     * Só o HUD, em PNG transparente de [w]×[h], para pôr sobre o vídeo que toca no navegador, e o
     * retângulo de cada mostrador (para o editor). [layout] substitui o atual (arrasto em andamento);
     * [live] = tocando: não espera tiles que ainda não chegaram.
     */
    fun hudImage(positionMs: Long, w: Int, h: Int, layout: HudLayout?, live: Boolean): Pair<ByteArray, Map<HudWidget, HudRect>> {
        val (r, tl, start, current, tiles) = synchronized(this) {
            PreviewInput(recording ?: error("Escolha o vídeo primeiro"), track?.timeline, startEpochMs, layout(), tiles())
        }
        val lw = w.coerceIn(64, 3840)
        val lh = h.coerceIn(64, 3840)
        val surface = Surface.makeRasterN32Premul(lw, lh)
        surface.canvas.clear(0)
        val bounds = HashMap<HudWidget, HudRect>()
        if (tl != null && start != null) {
            val pos = positionMs.coerceIn(0, (r.probe.durationMs - 1).coerceAtLeast(0))
            val l = (layout ?: current).let { l -> theme?.let { l.copy(theme = it) } ?: l }
            hudRenderer(tiles).draw(surface.canvas, lw.toFloat(), lh.toFloat(), tl.snapshotAt(start + pos), l, if (live) 0 else 3_000, bounds)
        }
        val png = checkNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)) { "falha ao gerar o HUD" }.bytes
        surface.close()
        return png to bounds
    }

    /** Um renderizador por thread do servidor (o HudRenderer guarda estado entre quadros). */
    private val renderers = ThreadLocal<Pair<TileSource?, SkiaHudRenderer>>()

    private fun hudRenderer(tiles: TileSource?): SkiaHudRenderer {
        renderers.get()?.takeIf { it.first === tiles }?.let { return it.second }
        return SkiaHudRenderer(tiles).also { renderers.set(tiles to it) }
    }

    private data class PreviewInput(val r: Recording, val tl: RideTimeline?, val start: Long?, val layout: HudLayout, val tiles: TileSource?)

    /** Um quadro pelo FFmpeg (no capítulo certo), já reduzido; null se não der para ler. */
    private fun grabFrame(r: Recording, positionMs: Long, width: Int): Image? {
        var local = positionMs
        var chapter = r.chapters.last()
        for ((i, d) in r.chapterDurationsMs.withIndex()) {
            if (local < d) { chapter = r.chapters[i]; break }
            local -= d
        }
        val cmd = listOf(
            Ffmpeg.ffmpeg, "-hide_banner", "-v", "error", "-nostdin", "-ss", "%.3f".format(java.util.Locale.US, local / 1000.0),
            "-i", chapter.path, "-frames:v", "1", "-vf", "scale=$width:-2", "-f", "image2pipe", "-c:v", "png", "-",
        )
        return try {
            val p = ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val bytes = p.inputStream.readBytes()
            if (!p.waitFor(30, TimeUnit.SECONDS)) p.destroyForcibly()
            if (bytes.isEmpty()) null else Image.makeFromEncoded(bytes)
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        val VIDEO_EXT = setOf("mp4", "mov", "m4v", "mkv")
        val TRACK_EXT = setOf("fit", "gpx", "tcx")

        /** Marca, na lista de trilhas, as enviadas pela página (ficam em `dados/trilhas`). */
        const val UPLOADED = "enviado:"
    }
}
