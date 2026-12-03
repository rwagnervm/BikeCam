package com.bikecam.render

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.sqrt

/**
 * Giro da câmera em torno da vertical (rad, horário positivo como o rumo), acumulado desde o início
 * da gravação, um valor a cada [STEP_S].
 */
class YawTrack(val yaw: DoubleArray) {
    val durationS: Double get() = yaw.size * STEP_S

    companion object {
        const val STEP_S = 0.5
    }
}

/**
 * Giroscópio e acelerômetro gravados pela GoPro no próprio MP4 (trilha `gpmd`, formato GPMF).
 * Vale para as câmeras sem GPS também. Só soma médias por passo, então um vídeo longo cabe na memória.
 */
object GoProMotion {
    private class Accumulator {
        val gyroSum = ArrayList<DoubleArray>()
        val gyroCount = ArrayList<Int>()
        val accel = DoubleArray(3)

        fun gyro(timeS: Double, x: Double, y: Double, z: Double) {
            val i = (timeS / YawTrack.STEP_S).toInt()
            while (gyroSum.size <= i) {
                gyroSum.add(DoubleArray(3))
                gyroCount.add(0)
            }
            val s = gyroSum[i]
            s[0] += x; s[1] += y; s[2] += z
            gyroCount[i]++
        }
    }

    /** [chapters] na ordem, com a duração de cada um; null se não houver giroscópio. */
    fun read(chapters: List<Pair<FileChannel, Double>>): YawTrack? {
        val acc = Accumulator()
        var start = 0.0
        for ((ch, durationS) in chapters) {
            val samples = Mp4Metadata.gpmfSamples(ch)
            for (s in samples) parsePayload(s.read(ch), start + s.startS, s.durationS, acc)
            start += durationS
        }
        return yaw(acc)
    }

    /** Payloads GPMF já lidos (hora de início e duração em s); para os testes. */
    internal fun fromPayloads(payloads: List<Triple<Double, Double, ByteBuffer>>): YawTrack? {
        val acc = Accumulator()
        for ((start, duration, data) in payloads) parsePayload(data, start, duration, acc)
        return yaw(acc)
    }

    private fun yaw(acc: Accumulator): YawTrack? {
        val a = acc.accel
        val norm = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        if (norm < 1e-6 || acc.gyroSum.size < 2) return null
        // Na média, o acelerômetro aponta para cima; o rumo cresce no sentido horário.
        val out = DoubleArray(acc.gyroSum.size)
        var total = 0.0
        for (i in out.indices) {
            val n = acc.gyroCount[i]
            if (n > 0) {
                val g = acc.gyroSum[i]
                total -= (g[0] * a[0] + g[1] * a[1] + g[2] * a[2]) / norm / n * YawTrack.STEP_S
            }
            out[i] = total
        }
        return YawTrack(out)
    }

    private fun parsePayload(b: ByteBuffer, startS: Double, durationS: Double, acc: Accumulator) {
        forEachKlv(b, 0, b.limit()) { key, _, _, _, p, end ->
            if (key != "DEVC") return@forEachKlv
            forEachKlv(b, p, end) { k2, _, _, _, p2, end2 ->
                if (k2 == "STRM") parseStream(b, p2, end2, startS, durationS, acc)
            }
        }
    }

    private fun parseStream(b: ByteBuffer, start: Int, end: Int, startS: Double, durationS: Double, acc: Accumulator) {
        var scale = 1.0
        forEachKlv(b, start, end) { key, type, size, count, p, _ ->
            when (key) {
                "SCAL" -> if (count > 0) {
                    scale = (if (type == 's' && size >= 2) b.getShort(p).toDouble() else if (size >= 4) b.getInt(p).toDouble() else 1.0)
                        .takeIf { it != 0.0 } ?: 1.0
                }
                "GYRO", "ACCL" -> if (type == 's' && size == 6) {
                    for (i in 0 until count) {
                        val o = p + i * 6
                        val x = b.getShort(o) / scale
                        val y = b.getShort(o + 2) / scale
                        val z = b.getShort(o + 4) / scale
                        if (key == "GYRO") {
                            acc.gyro(startS + durationS * i / count, x, y, z)
                        } else {
                            // Média por payload (≈1 s), para uma taxa diferente não pesar mais.
                            acc.accel[0] += x / count; acc.accel[1] += y / count; acc.accel[2] += z / count
                        }
                    }
                }
            }
        }
    }

    /** KLV: chave(4) tipo(1) tamanho(1) repetições(2) dados, alinhados em 4 bytes. */
    private inline fun forEachKlv(
        b: ByteBuffer, start: Int, end: Int,
        block: (key: String, type: Char, size: Int, count: Int, dataStart: Int, dataEnd: Int) -> Unit,
    ) {
        var p = start
        while (p + 8 <= end) {
            val key = String(CharArray(4) { (b.get(p + it).toInt() and 0xFF).toChar() })
            val type = (b.get(p + 4).toInt() and 0xFF).toChar()
            val size = b.get(p + 5).toInt() and 0xFF
            val count = b.getShort(p + 6).toInt() and 0xFFFF
            val dataEnd = p + 8 + size * count
            if (dataEnd > end) return
            block(key, type, size, count, p + 8, dataEnd)
            p += 8 + (size * count + 3) / 4 * 4
        }
    }
}
