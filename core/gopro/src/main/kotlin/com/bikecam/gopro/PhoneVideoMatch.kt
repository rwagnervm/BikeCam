package com.bikecam.gopro

import com.bikecam.render.GoProChapters
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Um vídeo da GoPro que já está no celular. [file] só para os baixados pelo BikeCam (podem ser apagados por ele). */
data class PhoneVideo(
    val uri: String,
    val name: String,
    val size: Long,
    /** Início da gravação (ou a melhor aproximação), epoch ms. */
    val epochMs: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val file: File? = null,
)

/** Uma gravação no celular, com os capítulos em ordem. */
data class PhoneRecording(val parts: List<PhoneVideo>) {
    val key: String get() = parts.first().uri
    val epochMs: Long get() = parts.first().epochMs
    val durationMs: Long get() = parts.sumOf { it.durationMs }
    val size: Long get() = parts.sumOf { it.size }
    val downloaded: Boolean get() = parts.all { it.file != null }
}

/** Agrupa os vídeos da GoPro que estão no celular ou no computador e os casa com a lista da câmera. */
object PhoneVideoMatch {
    /**
     * Junta os capítulos de cada gravação, das mais novas para as mais antigas. Cópias do mesmo capítulo
     * (o mesmo tamanho) contam uma vez, e o número de arquivo, que a câmera reusa, só vale a menos de
     * [SAME_RECORDING_MS].
     */
    fun group(videos: List<PhoneVideo>): List<PhoneRecording> {
        class Group(val key: String, val first: Long) { val parts = LinkedHashMap<Int, PhoneVideo>() }
        val groups = ArrayList<Group>()
        // Os baixados pelo app primeiro: de duas cópias iguais, fica a que o app pode apagar.
        for (v in videos.sortedWith(compareBy({ it.file == null }, { it.epochMs }))) {
            val ch = GoProChapters.parse(v.name)
            val key = ch?.group ?: v.uri
            val index = ch?.index ?: 0
            val same = groups.filter { it.key == key }
            if (same.any { it.parts[index]?.size == v.size }) continue
            val g = same.firstOrNull { index !in it.parts && abs(it.first - v.epochMs) < SAME_RECORDING_MS }
                ?: Group(key, v.epochMs).also { groups += it }
            g.parts[index] = v
        }
        return groups.map { g -> PhoneRecording(g.parts.toSortedMap().values.toList()) }.sortedByDescending { it.epochMs }
    }

    /** Os vídeos do celular que são a gravação inteira da câmera, ou null se faltar algum capítulo. */
    fun match(rec: GoProRecording, phone: List<PhoneRecording>): List<PhoneVideo>? {
        val all = phone.flatMap { it.parts }
        return rec.files.map { f ->
            val ch = GoProChapters.parse(f.name)
            all.firstOrNull { v ->
                v.size == f.size && (v.name == f.name || (ch != null && GoProChapters.parse(v.name) == ch))
            } ?: return null
        }
    }

    /**
     * Quanto somar à hora da lista da câmera (que não diz o fuso) para ter a hora real, medido num vídeo que
     * está nos dois lugares; null se não houver. Múltiplo de 15 min: só o fuso interessa.
     */
    fun cameraOffsetMs(camera: List<GoProRecording>, phone: List<PhoneRecording>): Long? = camera.firstNotNullOfOrNull { r ->
        val first = match(r, phone)?.first() ?: return@firstNotNullOfOrNull null
        val offset = Math.round((first.epochMs - r.createdSec * 1000) / QUARTER_MS.toDouble()) * QUARTER_MS
        offset.takeIf { abs(it) <= 14 * 3600_000L }
    }

    /** Data de criação do MP4 como o Android entrega: `20261128T200103.000Z`. */
    fun parseDate(text: String?): Long? = text?.let {
        runCatching {
            LocalDateTime.parse(it.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US)).toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()
    }

    private const val QUARTER_MS = 15 * 60_000L
    private const val SAME_RECORDING_MS = 12 * 3600_000L
}
