package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.hud.MapBackground
import com.bikecam.importer.ActivityReader
import com.bikecam.render.Mp4Metadata
import com.bikecam.render.OutputCodec
import com.bikecam.render.OutputResolution
import com.bikecam.render.RideTimeline
import com.bikecam.render.VideoStartCandidates
import com.bikecam.settings.MountOrientation
import java.io.File
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

private const val USAGE = """BikeCam Overlay PC

  overlay-pc serve [--port 8080] [--host 127.0.0.1] [--videos pasta] [--saida pasta]
      Abre a página local (http://localhost:8080): escolher vídeo e trilha, sincronizar com a
      prévia, escolher o layout e renderizar.

  overlay-pc gpus
      Testa os aceleradores do FFmpeg (NVENC, QSV, VA-API, AMF) e mostra os que funcionam.

  overlay-pc render --video GX010123.MP4 --track pedal.fit [opções]
      Desenha o HUD da trilha sobre o vídeo.

  overlay-pc bench --video GX010123.MP4 --track pedal.fit [--seconds 60] [opções]
      Renderiza o mesmo trecho com cada acelerador que funciona e compara a velocidade.

Opções:
  --out arquivo.mp4       saída (padrão: render_<vídeo>.mp4 ao lado do vídeo)
  --from S                começa S segundos depois do início do vídeo
  --seconds N             renderiza só N segundos
  --out-dir pasta         onde o bench grava os vídeos de teste (padrão ./bench)
  --start N               palpite de hora do vídeo (0 = o primeiro da lista mostrada)
  --offset-ms N           ajuste fino da sincronia (+ = o HUD adiantado em relação ao vídeo)
  --layout layout.json    layout exportado pelo app (padrão: o modelo "coluna")
  --map ruas|satelite|nenhum   fundo do mini-mapa (satélite precisa de MAPTILER_KEY)
  --accel auto|nvenc|qsv|vaapi|amf|cpu
  --codec h264|hevc
  --res 1080|4k|original
  --hud-fps N             quadros do HUD por segundo (padrão 10)

Variáveis: FFMPEG, FFPROBE, OVERLAY_DATA (cache dos mapas; padrão ./dados), MAPTILER_KEY,
OVERLAY_HOST (endereço do serve; o Docker usa 0.0.0.0), OVERLAY_HOSTS (outros nomes aceitos
na página, separados por vírgula, para abrir de outro computador), STRAVA_CLIENT_ID e
STRAVA_CLIENT_SECRET (app de API do Strava; também dá para digitar na página).
"""

fun main(args: Array<String>) {
    if (args.isEmpty() || args[0] in setOf("-h", "--help", "help")) {
        println(USAGE)
        return
    }
    try {
        val opts = Options.parse(args.drop(1))
        when (args[0]) {
            "serve" -> serve(opts)
            "gpus" -> gpus()
            "render" -> render(opts)
            "bench" -> bench(opts)
            else -> fail("comando desconhecido: ${args[0]}\n\n$USAGE")
        }
    } catch (e: IllegalArgumentException) {
        fail(e.message ?: e.toString())
    }
}

private fun fail(msg: String): Nothing {
    System.err.println(msg)
    exitProcess(1)
}

private class Options(private val map: Map<String, String>) {
    fun str(key: String): String? = map[key]
    fun int(key: String): Int? = map[key]?.let { it.toIntOrNull() ?: throw IllegalArgumentException("--$key espera um número: $it") }
    fun double(key: String): Double? = map[key]?.let { it.replace(',', '.').toDoubleOrNull() ?: throw IllegalArgumentException("--$key espera um número: $it") }
    fun file(key: String): File? = map[key]?.let(::File)
    fun required(key: String): File = file(key)?.takeIf { it.isFile } ?: throw IllegalArgumentException("--$key: arquivo não encontrado (${map[key] ?: "faltou"})")

    companion object {
        fun parse(args: List<String>): Options {
            val m = HashMap<String, String>()
            var i = 0
            while (i < args.size) {
                val a = args[i]
                require(a.startsWith("--") && i + 1 < args.size) { "opção inválida: $a" }
                m[a.removePrefix("--")] = args[i + 1]
                i += 2
            }
            return Options(m)
        }
    }
}

private fun serve(o: Options) {
    fun dir(opt: String, docker: String, local: String) = o.file(opt) ?: File(docker).takeIf { it.isDirectory } ?: File(local)
    val videos = dir("videos", "/videos", "videos").apply { mkdirs() }
    val out = dir("saida", "/saida", "saida").apply { mkdirs() }
    val data = File(System.getenv("OVERLAY_DATA") ?: "dados").apply { mkdirs() }
    val host = o.str("host") ?: System.getenv("OVERLAY_HOST") ?: "127.0.0.1"
    val port = o.int("port") ?: 8080
    val extraHosts = System.getenv("OVERLAY_HOSTS")?.split(',').orEmpty()
    WebServer(Workspace(videos, out, data, System.getenv("MAPTILER_KEY")), PcStrava(data), host, port, extraHosts).start()
    println("BikeCam Overlay PC em http://localhost:$port")
    println("Vídeos e trilhas: ${videos.absolutePath}")
    println("Saída: ${out.absolutePath}")
}

private fun gpus() {
    println(Ffmpeg.version() ?: fail("FFmpeg não encontrado (instale ou indique em FFMPEG)"))
    for (codec in OutputCodec.entries) {
        val found = Ffmpeg.detect(codec)
        println("${codec.label}: " + found.joinToString(", ") { it.label })
    }
}

/** Tudo que é igual entre render e bench: vídeo, trilha, sincronia, layout e mapa. */
private fun prepare(o: Options, encoder: Encoder, out: File? = null): RenderJob {
    val video = o.required("video")
    val trackFile = o.required("track")
    val data = trackFile.inputStream().use { ActivityReader.read(it) }
    val timeline = RideTimeline.from(data.samples)
    val zone = ZoneId.systemDefault()
    val info = try {
        java.nio.channels.FileChannel.open(video.toPath(), StandardOpenOption.READ).use { Mp4Metadata.read(it) }
    } catch (_: Exception) {
        null
    }
    val candidates = VideoStartCandidates.from(info, video.name, zone)
    val fmt = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss.SSS").withZone(zone)
    println("Trilha: ${trackFile.name} (${data.format}), ${fmt.format(Instant.ofEpochMilli(timeline.startEpochMs))} a ${fmt.format(Instant.ofEpochMilli(timeline.endEpochMs))}")
    println("Hora do vídeo (--start):")
    candidates.forEachIndexed { i, c -> println("  $i: ${fmt.format(Instant.ofEpochMilli(c.epochMs))}  ${c.description}") }
    val chosen = o.int("start") ?: 0
    val start = candidates.getOrNull(chosen)?.epochMs ?: timeline.startEpochMs.also {
        println("  sem metadado de hora: usando o início da trilha")
    }
    val videoStart = start - (o.int("offset-ms") ?: 0)
    if (videoStart !in timeline.startEpochMs..timeline.endEpochMs) {
        println("Atenção: o vídeo começa fora da trilha; o HUD fica sem dados (confira --start e --offset-ms).")
    }

    val layout = o.file("layout")?.let { f ->
        val default = HudLayout.defaultRender(MountOrientation.LANDSCAPE)
        HudLayout.fromJson(f.readText(), default) ?: throw IllegalArgumentException("layout inválido: ${f.name}")
    }
    val bg = when (o.str("map") ?: "ruas") {
        "ruas" -> MapBackground.STREETS
        "satelite", "satélite" -> MapBackground.SATELLITE
        "nenhum" -> MapBackground.NONE
        else -> throw IllegalArgumentException("--map: ruas, satelite ou nenhum")
    }
    val dataDir = File(System.getenv("OVERLAY_DATA") ?: "dados")
    val provider = PcTileProvider.of(bg, System.getenv("MAPTILER_KEY"))
    if (bg == MapBackground.SATELLITE && provider == null) println("Satélite sem MAPTILER_KEY: mapa só com a trilha.")
    val tiles = provider?.let { PcTileCache(File(dataDir, "mapas"), it) }

    return RenderJob(
        videos = listOf(video),
        timeline = timeline,
        videoStartEpochMs = videoStart,
        out = out ?: o.file("out") ?: File(video.absoluteFile.parentFile, "render_${video.nameWithoutExtension}.mp4"),
        fromMs = ((o.double("from") ?: 0.0) * 1000).toLong(),
        durationMs = o.double("seconds")?.let { (it * 1000).toLong() },
        layout = layout,
        tiles = tiles,
        encoder = encoder,
        resolution = when (o.str("res") ?: "original") {
            "1080" -> OutputResolution.P1080
            "4k" -> OutputResolution.P2160
            "original" -> OutputResolution.ORIGINAL
            else -> throw IllegalArgumentException("--res: 1080, 4k ou original")
        },
        hudFps = o.int("hud-fps") ?: 10,
    )
}

private fun codecOf(o: Options) = when (o.str("codec") ?: "h264") {
    "h264" -> OutputCodec.H264
    "hevc" -> OutputCodec.HEVC
    else -> throw IllegalArgumentException("--codec: h264 ou hevc")
}

/** Os codificadores que funcionam; com --accel, só aquele (falha se não funcionar). */
private fun encoders(o: Options): List<Encoder> {
    val found = Ffmpeg.detect(codecOf(o))
    val wanted = o.str("accel") ?: "auto"
    if (wanted == "auto") return found
    val accel = Accel.entries.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
        ?: throw IllegalArgumentException("--accel: auto, nvenc, qsv, vaapi, amf ou cpu")
    return listOf(found.firstOrNull { it.accel == accel } ?: throw IllegalArgumentException("${accel.label} não funcionou neste computador"))
}

private fun render(o: Options) {
    val job = prepare(o, encoders(o).first())
    println("Codificador: ${job.encoder.label}")
    var last = -1
    val r = HudVideoRender.run(job) { p ->
        val pct = (p * 100).toInt()
        if (pct / 5 != last / 5) {
            last = pct
            print("\r$pct%")
        }
    }
    println("\r100%  ${r.out}  (${r.width}x${r.height}, ${r.durationMs / 1000.0} s em ${r.wallMs / 1000.0} s, ${"%.2f".format(r.speed)}x)")
}

private fun bench(o: Options) {
    val accels = encoders(o)
    println("Codificadores: " + accels.joinToString { it.label })
    // Na pasta atual: o /tmp costuma ficar na partição do sistema, e cada teste 4K tem centenas de MB.
    val tmp = File(o.str("out-dir") ?: "bench").apply { mkdirs() }
    val rows = ArrayList<String>()
    for (a in accels) {
        val job = prepare(o, a, File(tmp, "bench_${a.accel.name.lowercase()}.mp4")).let { if (it.durationMs == null) it.copy(durationMs = 60_000) else it }
        print("${a.label}… ")
        try {
            val r = HudVideoRender.run(job)
            val line = "%-30s %6.1f s  %5.2fx tempo real  %s".format(a.label, r.wallMs / 1000.0, r.speed, "${r.width}x${r.height}, ${r.out.length() / 1_000_000} MB")
            println("ok")
            rows += line
        } catch (e: Exception) {
            println("falhou")
            rows += "%-30s falhou: %s".format(a.label, e.message?.lineSequence()?.take(3)?.joinToString(" | "))
        }
    }
    println()
    rows.forEach(::println)
    println("\nArquivos em ${tmp.path}")
}
