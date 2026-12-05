package com.bikecam.pc

import com.bikecam.render.OutputCodec
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Informações do vídeo de entrada, pelo ffprobe. */
data class VideoProbe(
    val width: Int,
    val height: Int,
    val fps: Double,
    val durationMs: Long,
    val codec: String,
    val hasAudio: Boolean,
    /** Rotação pedida pelo arquivo (celulares em retrato); o FFmpeg já gira ao decodificar. */
    val rotation: Int,
) {
    /** Tamanho depois da rotação automática do FFmpeg. */
    val displayWidth: Int get() = if (rotation % 180 != 0) height else width
    val displayHeight: Int get() = if (rotation % 180 != 0) width else height
}

/**
 * Mistura do HUD na própria GPU: o vídeo não sai da placa. Medido na Iris Xe com 4K: descer cada
 * quadro para a CPU, misturar e subir de novo custa 3,5 vezes o resto do trabalho. Precisa de um
 * FFmpeg mais novo que o 4.4 do Ubuntu 22.04 (o jellyfin-ffmpeg da imagem Docker tem).
 */
class GpuOverlay(
    /** Depois do -i do vídeo: manter os quadros decodificados na GPU. */
    val decodeArgs: List<String>,
    /** Sobe um quadro gerado na CPU (só no teste da detecção). */
    val testUpload: String,
    /**
     * Redimensiona na GPU e converte para 8 bits (NV12). Sempre aplicado, mesmo sem mudar o tamanho: a
     * GoPro grava HEVC de 10 bits (Main 10), e os codificadores H.264 por hardware só aceitam 8 bits.
     */
    val scale: (w: Int, h: Int) -> String,
    /** Leva o quadro do HUD (BGRA) para a GPU, no formato que o filtro de mistura aceita. */
    val hudUpload: String,
    val overlay: String,
    /** O filtro espera alfa pré-multiplicado (o formato do Skia) ou não. */
    val hudPremultiplied: Boolean,
    /** Filtro de rotação na GPU, recebendo a direção do `transpose` (clock, cclock, reversal). */
    val transpose: (dir: String) -> String,
) {
    /**
     * Início da cadeia na GPU: gira conforme os metadados ([rotation], em graus) e redimensiona.
     * Com os quadros na GPU o FFmpeg não aplica a rotação sozinho (como faz na CPU): uma GoPro
     * montada de cabeça para baixo sairia virada.
     */
    fun prepare(rotation: Int, w: Int, h: Int): String {
        val dir = when (((rotation % 360) + 360) % 360) {
            90 -> "cclock"
            180 -> "reversal"
            270 -> "clock"
            else -> null
        }
        return listOfNotNull(dir?.let(transpose), scale(w, h)).joinToString(",")
    }
}

/**
 * Onde a GPU entra: decodificar o vídeo, codificar a saída e, se der ([gpuOverlay]), misturar o
 * HUD. Sem a mistura na GPU, ela fica na CPU (o filtro `overlay`): os quadros decodificados descem
 * para a memória e sobem de novo para o codificador ([uploadFilter]).
 */
enum class Accel(
    val label: String,
    private val h264: String,
    private val hevc: String,
    /** Antes do -i: dispositivo e decodificação pela GPU (se falhar, o FFmpeg decodifica na CPU). */
    val inputArgs: List<String>,
    /** Fim do filtro, deixando os quadros no formato que o codificador aceita. */
    val uploadFilter: String,
    private val qualityArgs: List<String>,
    /**
     * Modos de controle de taxa, do preferido ao último recurso (a detecção usa o primeiro que
     * funcionar). Algumas iGPUs Intel só codificam em "low power", e o driver livre do Ubuntu
     * aceita aí só qualidade constante (CQP), sem bitrate.
     */
    val rateModes: List<RateMode> = listOf(RateMode.BITRATE),
    val gpuOverlay: GpuOverlay? = null,
) {
    NVENC(
        "NVIDIA (NVENC)", "h264_nvenc", "hevc_nvenc",
        listOf("-init_hw_device", "cuda=cu", "-hwaccel", "cuda", "-hwaccel_device", "cu", "-filter_hw_device", "cu"),
        "format=yuv420p", listOf("-preset", "p5", "-rc", "vbr"),
        gpuOverlay = GpuOverlay(
            decodeArgs = listOf("-hwaccel_output_format", "cuda"),
            testUpload = "format=nv12,hwupload_cuda",
            scale = { w, h -> "scale_cuda=$w:$h:format=nv12" },
            // overlay_cuda: HUD em yuva420p, alfa comum (não pré-multiplicado).
            hudUpload = "format=yuva420p,hwupload_cuda",
            overlay = "overlay_cuda",
            hudPremultiplied = false,
            transpose = { "transpose_cuda=dir=$it" },
        ),
    ),
    QSV(
        "Intel Quick Sync (QSV)", "h264_qsv", "hevc_qsv",
        listOf("-init_hw_device", "qsv=qs"), "format=nv12", listOf("-preset", "medium"),
        listOf(RateMode.BITRATE, RateMode.LOW_POWER_BITRATE),
    ),
    VAAPI(
        "VA-API (Intel/AMD no Linux)", "h264_vaapi", "hevc_vaapi",
        listOf(
            "-init_hw_device", "vaapi=va:${System.getenv("VAAPI_DEVICE") ?: "/dev/dri/renderD128"}",
            "-hwaccel", "vaapi", "-hwaccel_device", "va", "-filter_hw_device", "va",
        ),
        "format=nv12,hwupload", emptyList(),
        listOf(RateMode.BITRATE, RateMode.LOW_POWER_BITRATE, RateMode.LOW_POWER_CQP),
        GpuOverlay(
            decodeArgs = listOf("-hwaccel_output_format", "vaapi"),
            testUpload = "format=nv12,hwupload",
            scale = { w, h -> "scale_vaapi=w=$w:h=$h:format=nv12" },
            hudUpload = "format=bgra,hwupload",
            overlay = "overlay_vaapi",
            hudPremultiplied = true,
            transpose = { "transpose_vaapi=dir=$it" },
        ),
    ),
    AMF(
        "AMD (AMF, Windows)", "h264_amf", "hevc_amf",
        listOf("-hwaccel", "d3d11va"), "format=nv12", listOf("-quality", "balanced"),
    ),
    CPU(
        "CPU (x264/x265)", "libx264", "libx265",
        emptyList(), "format=yuv420p", listOf("-preset", "medium"),
    ),
    ;

    fun encoder(codec: OutputCodec) = if (codec == OutputCodec.HEVC) hevc else h264

    fun encodeArgs(codec: OutputCodec, bitrate: Int, mode: RateMode = rateModes.first()): List<String> = buildList {
        add("-c:v"); add(encoder(codec))
        addAll(qualityArgs)
        if (mode.lowPower) { add("-low_power"); add("1") }
        if (mode.constantQuality) {
            add("-rc_mode"); add("CQP")
            add("-qp"); add(if (codec == OutputCodec.HEVC) "24" else "22")
        } else {
            add("-b:v"); add(bitrate.toString())
            add("-maxrate"); add((bitrate * 3L / 2).toString())
            add("-bufsize"); add((bitrate * 2L).toString())
        }
        // Toca no QuickTime/Apple e no navegador.
        if (codec == OutputCodec.HEVC) { add("-tag:v"); add("hvc1") }
    }
}

enum class RateMode(val lowPower: Boolean, val constantQuality: Boolean, val label: String) {
    BITRATE(false, false, ""),
    LOW_POWER_BITRATE(true, false, " (low power)"),
    LOW_POWER_CQP(true, true, " (low power, qualidade constante)"),
}

/** Um codificador que passou no teste: o acelerador, o modo que funcionou e se mistura o HUD na GPU. */
data class Encoder(val accel: Accel, val codec: OutputCodec, val mode: RateMode, val gpuOverlay: Boolean = false) {
    val label: String get() = accel.label + mode.label + if (gpuOverlay) ", HUD misturado na GPU" else ""

    fun args(bitrate: Int) = accel.encodeArgs(codec, bitrate, mode)

    companion object {
        fun cpu(codec: OutputCodec) = Encoder(Accel.CPU, codec, RateMode.BITRATE)
    }
}

/** Chamadas ao FFmpeg e ao ffprobe (no PATH ou indicados por FFMPEG/FFPROBE). */
object Ffmpeg {
    val ffmpeg: String = System.getenv("FFMPEG") ?: "ffmpeg"
    val ffprobe: String = System.getenv("FFPROBE") ?: "ffprobe"

    fun version(): String? = run(listOf(ffmpeg, "-hide_banner", "-version"), 10)?.lineSequence()?.firstOrNull()

    fun probe(file: File): VideoProbe {
        val out = run(
            listOf(ffprobe, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", file.path), 60,
        ) ?: error("ffprobe falhou em ${file.name}")
        val json = JSONObject(out)
        val streams = json.getJSONArray("streams")
        var video: JSONObject? = null
        var audio = false
        for (i in 0 until streams.length()) {
            val s = streams.getJSONObject(i)
            when (s.optString("codec_type")) {
                "video" -> if (video == null && s.optJSONObject("disposition")?.optInt("attached_pic") != 1) video = s
                "audio" -> audio = true
            }
        }
        val v = video ?: error("${file.name} não tem vídeo")
        val (num, den) = v.optString("avg_frame_rate", "30/1").split('/').map { it.toDoubleOrNull() ?: 0.0 } + listOf(1.0)
        val fps = if (den > 0 && num > 0) num / den else 30.0
        val duration = (v.optString("duration").toDoubleOrNull() ?: json.getJSONObject("format").optString("duration").toDoubleOrNull() ?: 0.0)
        var rotation = v.optJSONObject("tags")?.optString("rotate")?.toIntOrNull() ?: 0
        v.optJSONArray("side_data_list")?.let { list ->
            for (i in 0 until list.length()) list.getJSONObject(i).optInt("rotation", 0).takeIf { it != 0 }?.let { rotation = it }
        }
        return VideoProbe(
            width = v.getInt("width"), height = v.getInt("height"), fps = fps,
            durationMs = (duration * 1000).toLong(), codec = v.optString("codec_name"),
            hasAudio = audio, rotation = ((rotation % 360) + 360) % 360,
        )
    }

    /**
     * Testa cada acelerador de verdade: codifica alguns quadros. Aparecer em `ffmpeg -encoders` não
     * garante driver nem placa. Devolve os que funcionaram, na ordem de preferência (CPU por último).
     */
    fun detect(codec: OutputCodec = OutputCodec.H264): List<Encoder> {
        val listed = run(listOf(ffmpeg, "-hide_banner", "-encoders"), 20).orEmpty()
        return Accel.entries.mapNotNull { a ->
            if (a != Accel.CPU && !listed.contains(" ${a.encoder(codec)} ")) return@mapNotNull null
            val mode = a.rateModes.firstOrNull { works(a, codec, it) } ?: return@mapNotNull null
            Encoder(a, codec, mode, gpuOverlay = a.gpuOverlay != null && overlayWorks(a, codec, mode))
        }
            // Quem mistura o HUD na GPU primeiro: medido na Iris Xe em 4K, VA-API com a mistura na
            // GPU fez 0,61x do tempo real contra 0,39x do Quick Sync com a mistura na CPU.
            .sortedByDescending { it.gpuOverlay }
    }

    /** Testa a mistura na GPU com dois quadros gerados (o vídeo e um HUD meio transparente). */
    private fun overlayWorks(a: Accel, codec: OutputCodec, mode: RateMode): Boolean {
        val g = a.gpuOverlay ?: return false
        val filters = run(listOf(ffmpeg, "-hide_banner", "-filters"), 20).orEmpty()
        if (!filters.contains(" ${g.overlay} ")) return false
        val cmd = buildList {
            addAll(listOf(ffmpeg, "-hide_banner", "-v", "error", "-nostdin"))
            addAll(a.inputArgs.devicesOnly())
            addAll(listOf("-f", "lavfi", "-i", "testsrc2=s=1920x1080:r=30"))
            addAll(listOf("-f", "lavfi", "-i", "color=c=white@0.5:s=1920x1080:r=10,format=bgra"))
            add("-filter_complex")
            add("[0:v]${g.testUpload}[base];[1:v]${g.hudUpload}[hud];[base][hud]${g.overlay}[out]")
            addAll(listOf("-map", "[out]", "-frames:v", "60"))
            addAll(a.encodeArgs(codec, 8_000_000, mode))
            addAll(listOf("-f", "null", "-"))
        }
        return run(cmd, 60) != null
    }

    private fun works(a: Accel, codec: OutputCodec, mode: RateMode): Boolean {
        val cmd = buildList {
            addAll(listOf(ffmpeg, "-hide_banner", "-v", "error", "-nostdin"))
            // Só o dispositivo: sem decodificação pela GPU, porque a entrada é gerada.
            addAll(a.inputArgs.devicesOnly())
            // 1080p e 60 quadros: algumas GPUs só falham depois dos primeiros quadros.
            addAll(listOf("-f", "lavfi", "-i", "testsrc2=s=1920x1080:r=30", "-frames:v", "60"))
            addAll(listOf("-vf", a.uploadFilter))
            addAll(a.encodeArgs(codec, 8_000_000, mode))
            addAll(listOf("-f", "null", "-"))
        }
        return run(cmd, 60) != null
    }

    /** Tira "-hwaccel X" e "-hwaccel_device Y", mantendo a criação de dispositivos. */
    private fun List<String>.devicesOnly(): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < size) {
            if (this[i] == "-hwaccel" || this[i] == "-hwaccel_device") { i += 2; continue }
            out += this[i]
            i++
        }
        return out
    }

    /** Roda e devolve a saída padrão, ou null se falhar ou passar de [timeoutS]. */
    private fun run(cmd: List<String>, timeoutS: Long): String? {
        // Saída num arquivo: ler o pipe direto travaria além do limite se o processo não terminasse.
        val out = File.createTempFile("overlay-pc", ".out")
        return try {
            val p = ProcessBuilder(cmd).redirectOutput(out).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                null
            } else if (p.exitValue() == 0) out.readText() else null
        } catch (_: Exception) {
            null
        } finally {
            out.delete()
        }
    }
}
