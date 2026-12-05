package com.bikecam.pc

import com.bikecam.render.OutputCodec
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Cópia leve da gravação para a prévia tocar no navegador: H.264 com o lado maior em [LONG_SIDE] px,
 * um quadro-chave por segundo (para pular rápido) e o áudio original. O navegador não toca o HEVC de
 * 10 bits da GoPro, e um quadro tirado do original pelo FFmpeg leva uns 2 s em 4K.
 *
 * Fica em `dados/previas`, com o nome derivado dos arquivos (caminho, tamanho e data), e é feita uma
 * vez por gravação. Os capítulos entram juntos.
 */
class PreviewVideo(private val dir: File) {
    class Job(val recording: Recording, val out: File) {
        @Volatile var progress = 0f
        @Volatile var error: String? = null
        @Volatile var done = false
        @Volatile var process: Process? = null
    }

    @Volatile var current: Job? = null
        private set

    /** Começa (ou reaproveita) a cópia de [r] numa thread própria; [encoders] diz se há GPU. */
    @Synchronized
    fun prepare(r: Recording, encoders: List<Encoder>?) {
        val out = File(dir, key(r) + ".mp4")
        if (current?.out == out) return
        current?.process?.destroy()
        val job = Job(r, out)
        current = job
        if (out.isFile) {
            job.progress = 1f
            job.done = true
            return
        }
        Thread {
            try {
                dir.mkdirs()
                prune(keep = out)
                val gpu = encoders?.firstOrNull { it.codec == OutputCodec.H264 && it.gpuOverlay }
                val ok = gpu != null && runCatching { encode(job, gpu) }.isSuccess
                if (!ok && current === job) encode(job, null)
                job.progress = 1f
            } catch (e: Exception) {
                if (current === job) job.error = e.message ?: e.javaClass.simpleName
            } finally {
                job.done = true
            }
        }.apply { isDaemon = true; name = "overlay-pc-previa" }.start()
    }

    /** Arquivo pronto da gravação [r], ou null. */
    fun fileFor(r: Recording): File? = current?.takeIf { it.recording === r && it.done && it.error == null && it.out.isFile }?.out

    private fun encode(job: Job, gpu: Encoder?) {
        val r = job.recording
        val p = r.probe
        val k = LONG_SIDE.toDouble() / maxOf(p.displayWidth, p.displayHeight)
        val w = even(p.displayWidth * minOf(1.0, k))
        val h = even(p.displayHeight * minOf(1.0, k))
        val tmp = File(dir, "." + job.out.name)
        val concat = if (r.chapters.size > 1) {
            File(dir, "." + job.out.nameWithoutExtension + ".txt").apply {
                writeText(r.chapters.joinToString("") { "file '${it.absolutePath.replace("'", "'\\''")}'\n" })
            }
        } else {
            null
        }
        val cmd = buildList {
            addAll(listOf(Ffmpeg.ffmpeg, "-hide_banner", "-nostdin", "-y", "-v", "error", "-nostats", "-progress", "pipe:2"))
            val g = gpu?.accel?.gpuOverlay
            if (gpu != null && g != null) {
                addAll(gpu.accel.inputArgs)
                addAll(g.decodeArgs)
            }
            if (concat != null) addAll(listOf("-f", "concat", "-safe", "0", "-i", concat.path)) else addAll(listOf("-i", r.chapters.single().path))
            addAll(listOf("-map", "0:v:0", "-map", "0:a:0?"))
            if (gpu != null && g != null) {
                addAll(listOf("-vf", g.prepare(p.rotation, w, h)))
                addAll(gpu.accel.encodeArgs(OutputCodec.H264, BITRATE, gpu.mode))
            } else {
                addAll(listOf("-vf", "scale=$w:$h,format=yuv420p", "-c:v", "libx264", "-preset", "veryfast", "-crf", "28"))
            }
            addAll(listOf("-g", p.fps.toInt().coerceAtLeast(1).toString(), "-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart", "-f", "mp4", tmp.path))
        }
        val proc = ProcessBuilder(cmd).start()
        job.process = proc
        val log = StringBuilder()
        proc.errorStream.bufferedReader().forEachLine { line ->
            if (line.startsWith("out_time_us=")) {
                line.substringAfter('=').toLongOrNull()?.let { job.progress = (it / 1000f / p.durationMs).coerceIn(0f, 0.99f) }
            } else if (!line.contains('=') || line.startsWith("[")) {
                log.appendLine(line)
            }
        }
        val finished = proc.waitFor(6, TimeUnit.HOURS)
        concat?.delete()
        if (!finished || proc.exitValue() != 0 || current !== job) {
            tmp.delete()
            error("Falha ao preparar a prévia: " + log.toString().lines().lastOrNull { it.isNotBlank() }.orEmpty())
        }
        check(tmp.renameTo(job.out)) { "Falha ao guardar a prévia" }
    }

    /** Guarda só as [KEEP] cópias mais recentes (1 h de vídeo dá ~2 GB). */
    private fun prune(keep: File) {
        dir.listFiles { f -> f.isFile && f.extension == "mp4" && f != keep }.orEmpty()
            .sortedByDescending { it.lastModified() }.drop(KEEP - 1).forEach { it.delete() }
    }

    private fun even(v: Double) = (v / 2).toInt() * 2

    private fun key(r: Recording): String {
        val md = MessageDigest.getInstance("SHA-256")
        r.chapters.forEach { md.update("${it.absolutePath}|${it.length()}|${it.lastModified()};".toByteArray()) }
        md.update("v$LONG_SIDE".toByteArray())
        return r.name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40) + "_" + md.digest().take(6).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val LONG_SIDE = 1280
        const val BITRATE = 4_000_000
        const val KEEP = 5
    }
}
