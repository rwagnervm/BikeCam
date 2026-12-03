package com.bikecam.gopro

import com.bikecam.render.GoProChapters
import org.json.JSONObject

/** Um arquivo de vídeo no cartão da GoPro. */
data class GoProFile(
    /** Pasta dentro de DCIM (ex.: `100GOPRO`). */
    val dir: String,
    val name: String,
    val size: Long,
    /** Hora de criação segundo a câmera (segundos desde 1970). */
    val createdSec: Long,
) {
    val path: String get() = "$dir/$name"
}

/** Uma gravação da câmera: um ou mais capítulos, em ordem. */
data class GoProRecording(val files: List<GoProFile>) {
    val key: String get() = files.first().path
    val size: Long get() = files.sumOf { it.size }
    val createdSec: Long get() = files.first().createdSec
}

/**
 * Detalhes de um arquivo, pedidos à parte. [rotation] = graus (horário) para ver o vídeo em pé; [width] e
 * [height] já são os do vídeo em pé.
 */
data class GoProInfo(val durationSec: Int?, val width: Int?, val height: Int?, val fps: Float?, val rotation: Int = 0)

/** Respostas JSON da GoPro (Open GoPro, HTTP), sem Android. Os números vêm como texto. */
object GoProMedia {
    /** `/gopro/media/list` → só os vídeos MP4 (fotos e time-lapse de fotos ficam de fora). */
    fun parseList(json: String): List<GoProFile> {
        val media = JSONObject(json).optJSONArray("media") ?: return emptyList()
        val out = ArrayList<GoProFile>()
        for (i in 0 until media.length()) {
            val folder = media.getJSONObject(i)
            val dir = folder.optString("d")
            val files = folder.optJSONArray("fs") ?: continue
            for (k in 0 until files.length()) {
                val f = files.getJSONObject(k)
                val name = f.optString("n")
                val size = f.optString("s").toLongOrNull() ?: continue
                if (!SAFE.matches(dir) || !SAFE.matches(name)) continue // vira caminho de arquivo no celular
                if (!name.endsWith(".MP4", ignoreCase = true)) continue
                out += GoProFile(dir, name, size, f.optString("cre").toLongOrNull() ?: 0L)
            }
        }
        return out
    }

    fun parseInfo(json: String): GoProInfo {
        val o = JSONObject(json)
        val num = o.optString("fps").toFloatOrNull()
        val den = o.optString("fps_denom").toFloatOrNull()?.takeIf { it > 0 } ?: 1f
        val rotation = o.optString("rot").toIntOrNull() ?: 0
        val w = o.optString("w").toIntOrNull()
        val h = o.optString("h").toIntOrNull()
        val swap = rotation == 90 || rotation == 270
        return GoProInfo(
            durationSec = o.optString("dur").toIntOrNull(),
            width = if (swap) h else w,
            height = if (swap) w else h,
            fps = num?.let { it / den },
            rotation = rotation,
        )
    }

    /** Junta os capítulos de cada gravação; as mais novas primeiro. */
    fun recordings(files: List<GoProFile>): List<GoProRecording> =
        files.groupBy { f -> f.dir + "/" + (GoProChapters.parse(f.name)?.group ?: f.name) }
            .values
            .map { list -> GoProRecording(list.sortedBy { GoProChapters.parse(it.name)?.index ?: 0 }) }
            .sortedByDescending { it.createdSec }

    private val SAFE = Regex("""[A-Za-z0-9_][A-Za-z0-9_.\-]*""")
}
