package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudWidget
import com.bikecam.hud.TileSource
import com.bikecam.render.OutputCodec
import com.bikecam.render.OutputResolution
import com.bikecam.render.RenderPlan
import com.bikecam.render.RideTimeline
import com.bikecam.settings.MountOrientation
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import kotlin.math.ceil

/**
 * Um vídeo com HUD: o trecho [fromMs] + [durationMs] da gravação [videos] (um arquivo, ou os
 * capítulos de uma gravação da GoPro, em ordem), com a trilha [timeline].
 */
data class RenderJob(
    val videos: List<File>,
    val timeline: RideTimeline,
    /** Hora (epoch ms) do primeiro quadro do vídeo (início da gravação), já com o ajuste fino. */
    val videoStartEpochMs: Long,
    val out: File,
    val fromMs: Long = 0,
    /** null = até o fim do vídeo. */
    val durationMs: Long? = null,
    val layout: HudLayout? = null,
    val tiles: TileSource? = null,
    val encoder: Encoder = Encoder.cpu(OutputCodec.H264),
    val resolution: OutputResolution = OutputResolution.ORIGINAL,
    /**
     * Quadros do HUD por segundo. Os números e o mapa mudam devagar: 10 por segundo bastam e
     * custam um terço de 30 (cada quadro 4K são 33 MB pelo pipe).
     */
    val hudFps: Int = 10,
)

/** Acompanha e interrompe uma renderização (a página web mostra o progresso e tem "Cancelar"). */
class RenderControl {
    @Volatile var stage: String = "Preparando…"
        internal set

    @Volatile var progress: Float = 0f
        internal set

    @Volatile var cancelled = false
        private set

    @Volatile internal var process: Process? = null

    fun cancel() {
        cancelled = true
        process?.destroy()
    }
}

class RenderCancelled : RuntimeException("Renderização cancelada")

data class RenderResult(val out: File, val width: Int, val height: Int, val durationMs: Long, val hudFrames: Int, val wallMs: Long) {
    /** Velocidade em relação ao tempo real (2,0 = um minuto de vídeo em 30 s). */
    val speed: Double get() = if (wallMs > 0) durationMs.toDouble() / wallMs else 0.0
}

/**
 * Renderiza com o FFmpeg: ele decodifica o vídeo (na GPU, se houver), recebe os quadros do HUD pela
 * entrada padrão (BGRA pré-multiplicado, o formato do Skia), sobrepõe na CPU e codifica (na GPU, se
 * houver). O áudio é copiado sem recodificar.
 */
object HudVideoRender {
    /**
     * Com a mistura na GPU, se o FFmpeg falhar (um vídeo de 10 bits que a placa não decodifica,
     * por exemplo), tenta de novo com a mistura na CPU.
     */
    fun run(job: RenderJob, control: RenderControl = RenderControl(), onProgress: (Float) -> Unit = {}): RenderResult = try {
        runOnce(job, control, onProgress)
    } catch (e: IllegalStateException) {
        if (!job.encoder.gpuOverlay || control.cancelled) throw e
        System.err.println("Mistura na GPU falhou; tentando na CPU. ${e.message?.lineSequence()?.firstOrNull { it.isNotBlank() && !it.startsWith("FFmpeg") }.orEmpty()}")
        runOnce(job.copy(encoder = job.encoder.copy(gpuOverlay = false)), control, onProgress)
    }

    /** Os capítulos juntos: tamanho, quadros/s e áudio do primeiro; duração somada. */
    fun probe(videos: List<File>): VideoProbe {
        require(videos.isNotEmpty()) { "Nenhum vídeo" }
        val probes = videos.map(Ffmpeg::probe)
        return probes.first().copy(durationMs = probes.sumOf { it.durationMs })
    }

    private fun runOnce(job: RenderJob, control: RenderControl, onProgress: (Float) -> Unit): RenderResult {
        control.stage = "Lendo o vídeo…"
        val probe = probe(job.videos)
        val (w, h) = RenderPlan.outputSize(probe.displayWidth, probe.displayHeight, job.resolution)
        val available = (probe.durationMs - job.fromMs).coerceAtLeast(0)
        val durationMs = job.durationMs?.coerceAtMost(available) ?: available
        require(durationMs > 0) { "Trecho vazio: o vídeo tem ${probe.durationMs / 1000} s" }
        val orientation = if (h > w) MountOrientation.PORTRAIT else MountOrientation.LANDSCAPE
        val layout = job.layout ?: HudLayout.defaultRender(orientation)
        val bitrate = RenderPlan.videoBitrate(w, h, probe.fps.toFloat(), job.encoder.codec)
        val firstEpoch = job.videoStartEpochMs + job.fromMs

        job.tiles?.let {
            control.stage = "Baixando o mapa…"
            prefetchTiles(job.timeline, layout, it, w, h, firstEpoch, durationMs, control)
        }
        if (control.cancelled) throw RenderCancelled()

        val hudFrames = ceil(durationMs * job.hudFps / 1000.0).toInt() + 1
        job.out.absoluteFile.parentFile?.mkdirs()
        // Capítulos: o demuxer concat do FFmpeg junta os arquivos sem recodificar.
        val concat = if (job.videos.size > 1) {
            File(job.out.absoluteFile.parentFile, ".${job.out.nameWithoutExtension}.capitulos.txt").apply {
                writeText(job.videos.joinToString("") { "file '${it.absolutePath.replace("'", "'\\''")}'\n" })
            }
        } else {
            null
        }
        val crop = if (job.encoder.gpuOverlay) {
            control.stage = "Preparando a GPU…"
            gpuPadding(job, probe, w, h, bitrate, concat)
        } else {
            null
        }
        val cmd = command(job, probe, w, h, durationMs, bitrate, concat, crop)
        val started = System.currentTimeMillis()
        control.stage = "Renderizando…"
        val proc = ProcessBuilder(cmd).start()
        control.process = proc
        val log = StringBuilder()
        val stderr = Thread {
            proc.errorStream.bufferedReader().forEachLine { line ->
                if (line.startsWith("out_time_us=")) {
                    line.substringAfter('=').toLongOrNull()?.let {
                        val p = (it / 1000f / durationMs).coerceIn(0f, 1f)
                        control.progress = p
                        onProgress(p)
                    }
                } else if (!line.contains('=') || line.startsWith("[")) {
                    synchronized(log) { log.appendLine(line) }
                }
            }
        }.apply { isDaemon = true; start() }

        val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        // O Skia desenha pré-multiplicado; o overlay_cuda quer alfa comum, e o readPixels converte.
        val premultiplied = !job.encoder.gpuOverlay || job.encoder.accel.gpuOverlay?.hudPremultiplied != false
        val outInfo = if (premultiplied) info else ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)

        // Os quadros do HUD são desenhados em paralelo (em 4K, um quadro leva de 25 a 100 ms de CPU,
        // conforme a máquina) e escritos no FFmpeg na ordem. Cada thread tem o seu renderizador e o
        // seu quadro; a janela limita quantos quadros prontos esperam na memória (33 MB cada em 4K).
        class Painter : AutoCloseable {
            val renderer = SkiaHudRenderer(job.tiles)
            val bitmap = Bitmap().apply { check(allocPixels(info)) { "sem memória para o quadro do HUD ${w}x$h" } }
            val canvas = Canvas(bitmap)
            override fun close() { canvas.close(); bitmap.close() }
        }
        val painters = java.util.Collections.synchronizedList(ArrayList<Painter>())
        val local = ThreadLocal.withInitial { Painter().also { painters.add(it) } }
        val workers = hudWorkers(w, h)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(workers) { r -> Thread(r, "overlay-pc-hud").apply { isDaemon = true } }
        fun paint(i: Int): ByteArray {
            val p = local.get()
            p.canvas.clear(0)
            val t = firstEpoch + i * 1000L / job.hudFps
            p.renderer.draw(p.canvas, w.toFloat(), h.toFloat(), job.timeline.snapshotAt(t), layout, waitForTilesMs = TILE_WAIT_MS)
            return checkNotNull(p.bitmap.readPixels(outInfo, w * 4, 0, 0)) { "falha ao ler o quadro do HUD" }
        }
        try {
            proc.outputStream.use { pipe ->
                val window = ArrayDeque<java.util.concurrent.Future<ByteArray>>()
                var next = 0
                while (!control.cancelled && (next < hudFrames || window.isNotEmpty())) {
                    while (next < hudFrames && window.size < workers + 2) {
                        val i = next++
                        window.addLast(pool.submit<ByteArray> { paint(i) })
                    }
                    val frame = try {
                        window.removeFirst().get()
                    } catch (e: java.util.concurrent.ExecutionException) {
                        throw e.cause ?: e
                    }
                    pipe.write(frame)
                }
            }
        } catch (_: java.io.IOException) {
            // O FFmpeg parou de ler (terminou o vídeo antes, falhou ou foi cancelado). Ele pode levar um
            // instante para sair depois de fechar o pipe; o código de saída e o log dizem o que houve.
            if (!proc.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly()
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)
            synchronized(painters) { painters.forEach { it.close() } }
        }
        if (control.cancelled) proc.destroy()
        val code = proc.waitFor()
        stderr.join(2_000)
        control.process = null
        concat?.delete()
        if (control.cancelled) {
            job.out.delete()
            throw RenderCancelled()
        }
        if (code != 0) {
            throw IllegalStateException("FFmpeg terminou com erro $code:\n" + synchronized(log) { log.toString().takeLast(3_000) })
        }
        control.progress = 1f
        onProgress(1f)
        return RenderResult(job.out, w, h, durationMs, hudFrames, System.currentTimeMillis() - started)
    }

    /** Linha de comando do FFmpeg (exposta para os testes e para mostrar na página). */
    /**
     * Sobra (largura, altura) que a mistura na GPU deixa nos quadros: o `overlay_cuda` do FFmpeg 8
     * devolve quadros alinhados a 32 linhas (2176 em vez de 2160, 1088 em vez de 1080) quando a base
     * vem do decodificador, e o vídeo ganharia uma faixa verde embaixo. Só acontece com quadros do
     * vídeo de verdade (com quadros de teste, não), então mede com 2 quadros dele, pela mesma cadeia
     * de filtros. null = sem sobra (ou não deu para medir).
     */
    private fun gpuPadding(job: RenderJob, probe: VideoProbe, w: Int, h: Int, bitrate: Int, concat: File?): Pair<Int, Int>? {
        val tmp = File(job.out.absoluteFile.parentFile, ".${job.out.nameWithoutExtension}.medida.mp4")
        return try {
            val cmd = command(job.copy(out = tmp), probe, w, h, 1_000, bitrate, concat).toMutableList()
            val hud = cmd.indexOf("pipe:0")
            // O HUD vira uma imagem transparente gerada pelo FFmpeg; 2 quadros bastam.
            cmd.subList(hud - 9, hud + 1).clear()
            cmd.addAll(hud - 9, listOf("-f", "lavfi", "-i", "color=c=black@0.0:s=${w}x$h:r=${job.hudFps},format=bgra"))
            cmd.add(cmd.size - 1, "-frames:v")
            cmd.add(cmd.size - 1, "2")
            val p = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return null
            }
            if (p.exitValue() != 0 || !tmp.isFile) return null
            val coded = Ffmpeg.probe(tmp)
            (coded.width - w to coded.height - h).takeIf { (dw, dh) -> dw in 1..64 || dh in 1..64 }
                ?.let { (dw, dh) -> dw.coerceAtLeast(0) to dh.coerceAtLeast(0) }
        } catch (_: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }

    fun command(
        job: RenderJob, probe: VideoProbe, w: Int, h: Int, durationMs: Long, bitrate: Int, concatList: File? = null,
        crop: Pair<Int, Int>? = null,
    ): List<String> = buildList {
        addAll(listOf(Ffmpeg.ffmpeg, "-hide_banner", "-nostdin", "-y", "-v", "error", "-nostats", "-progress", "pipe:2"))
        val accel = job.encoder.accel
        val gpu = accel.gpuOverlay?.takeIf { job.encoder.gpuOverlay }
        addAll(accel.inputArgs)
        gpu?.let { addAll(it.decodeArgs) }
        if (job.fromMs > 0) { add("-ss"); add(seconds(job.fromMs)) }
        add("-t"); add(seconds(durationMs))
        if (concatList != null) {
            addAll(listOf("-f", "concat", "-safe", "0", "-i", concatList.path))
        } else {
            add("-i"); add(job.videos.single().path)
        }
        addAll(listOf("-f", "rawvideo", "-pix_fmt", "bgra", "-s", "${w}x$h", "-framerate", job.hudFps.toString(), "-i", "pipe:0"))
        val resize = w != probe.displayWidth || h != probe.displayHeight
        add("-filter_complex")
        if (gpu != null) {
            add("[0:v]${gpu.prepare(probe.rotation, w, h)}[base];[1:v]${gpu.hudUpload}[hud];[base][hud]${gpu.overlay}=eof_action=repeat[out]")
        } else {
            val scale = if (resize) "scale=$w:$h:flags=bicubic," else ""
            add("[0:v]${scale}setsar=1[base];[base][1:v]overlay=alpha=premultiplied:eof_action=repeat:format=auto,${accel.uploadFilter}[out]")
        }
        add("-map"); add("[out]")
        if (probe.hasAudio) { addAll(listOf("-map", "0:a:0", "-c:a", "copy")) }
        addAll(job.encoder.args(bitrate))
        // Sobra da mistura na GPU: marca o recorte no próprio vídeo, sem recodificar (o player mostra só w×h).
        crop?.let { (right, bottom) ->
            val bsf = if (job.encoder.codec == OutputCodec.HEVC) "hevc_metadata" else "h264_metadata"
            addAll(listOf("-bsf:v", "$bsf=crop_right=$right:crop_bottom=$bottom"))
        }
        addAll(listOf("-movflags", "+faststart"))
        add(job.out.path)
    }

    /**
     * Threads para o HUD: um núcleo fica para o FFmpeg e o resto desenha, até 6. A memória limita
     * também: cada thread segura um quadro inteiro do Skia e a janela guarda outros já prontos.
     */
    private fun hudWorkers(w: Int, h: Int): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        val frameBytes = w.toLong() * h * 4
        val byMemory = (Runtime.getRuntime().maxMemory() / 3 / (frameBytes * 2)).toInt()
        return minOf(cores - 1, 6, byMemory).coerceAtLeast(1)
    }

    private fun seconds(ms: Long) = String.format(java.util.Locale.US, "%.3f", ms / 1000.0)

    /**
     * Desenha só o mapa ao longo do trecho, esperando os tiles, para baixá-los antes de começar
     * (a rota é conhecida). O quadro tem o tamanho da saída porque o zoom depende dele.
     */
    private fun prefetchTiles(
        timeline: RideTimeline, layout: HudLayout, tiles: TileSource, w: Int, h: Int, startEpochMs: Long, durationMs: Long,
        control: RenderControl,
    ) {
        val mapOnly = layout.copy(placements = layout.placements.map { it.copy(enabled = it.enabled && it.widget == HudWidget.MAP) })
        if (mapOnly.placements.none { it.enabled }) return
        val renderer = SkiaHudRenderer(tiles)
        val bitmap = Bitmap().apply { allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)) }
        Canvas(bitmap).use { canvas ->
            var t = 0L
            while (t <= durationMs && !control.cancelled) {
                control.progress = 0f
                renderer.draw(canvas, w.toFloat(), h.toFloat(), timeline.snapshotAt(startEpochMs + t), mapOnly, waitForTilesMs = PREFETCH_WAIT_MS)
                t += PREFETCH_STEP_MS
            }
        }
        bitmap.close()
    }

    private const val TILE_WAIT_MS = 500L
    private const val PREFETCH_STEP_MS = 2_000L
    private const val PREFETCH_WAIT_MS = 4_000L
}
