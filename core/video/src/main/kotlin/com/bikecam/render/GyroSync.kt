package com.bikecam.render

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** Posições da trilha, para comparar o rumo com o giro da câmera. */
class TrackPositions(val epochMs: LongArray, val lat: DoubleArray, val lon: DoubleArray)

/**
 * Descobre quanto o relógio da câmera está errado comparando as curvas: o giro medido pelo giroscópio
 * da GoPro contra o rumo da trilha, para cada atraso possível. Vence o atraso com a menor diferença;
 * a confiança vem de quanto ele é melhor que o segundo colocado.
 *
 * Validado em vídeos reais (HERO11 Mini, trilha a cada 8 s): quatro gravações do mesmo passeio deram
 * −19 a −21 s, conferidas pela imagem. Contra 160–210 trechos errados por vídeo, nenhum de mais de 40 s
 * passou de [RELIABLE_RATIO] com erro até [MAX_RMS_DEG].
 */
object GyroSync {
    enum class Confidence { RELIABLE, LIKELY, NONE }

    /** [offsetMs]: somar à hora de início suposta. */
    data class Result(val offsetMs: Long, val rmsDeg: Double, val ratio: Double, val confidence: Confidence)

    const val RANGE_S = 120
    private const val RELIABLE_RATIO = 4.0
    private const val LIKELY_RATIO = 1.8
    private const val MAX_RMS_DEG = 1.2
    /** Curvas fechadas são mais mal descritas por uma trilha a cada 8 s: o limite cresce com elas. */
    private const val MAX_RMS_FRACTION = 0.06
    private const val MIN_AMPLITUDE_DEG = 5.0
    private const val MIN_DURATION_S = 40.0
    /** Trecho usado de um vídeo longo: o de mais curvas. Além disso a deriva do giroscópio pesa. */
    private const val WINDOW_S = 180.0
    private const val SMOOTH_STEPS = 13
    private const val HALF_CHORD_S = 3.0
    private const val MIN_SPEED_MPS = 1.5
    private const val MIN_MOVING = 0.7
    private const val MAX_DRIFT = 0.003
    /** Vizinhança do melhor atraso que não conta como "segundo colocado". */
    private const val NEAR_S = 8.0
    private const val MAX_GAP_S = 20.0
    private const val STEP = YawTrack.STEP_S

    /** null se o vídeo for curto, não tiver curvas ou a trilha não cobrir o trecho. */
    fun estimate(yaw: YawTrack, track: TrackPositions, videoStartEpochMs: Long): Result? {
        if (yaw.durationS < MIN_DURATION_S || track.epochMs.size < 4) return null
        val smooth = smooth(yaw.yaw)
        val len = minOf(smooth.size, (WINDOW_S / STEP).toInt())
        val from = bestWindow(smooth, len)
        val r = smooth.copyOfRange(from, from + len)
        val amplitude = Math.toDegrees(r.max() - r.min())
        if (amplitude < MIN_AMPLITUDE_DEG) return null

        // Rumo e velocidade da trilha em toda a faixa de busca.
        val pad = (RANGE_S / STEP).toInt()
        val t0 = videoStartEpochMs / 1000.0 + (from - pad) * STEP
        val path = Path(track)
        val n = len + 2 * pad
        val heading = DoubleArray(n)
        val moving = BooleanArray(n)
        var last = Double.NaN
        for (i in 0 until n) {
            val t = t0 + i * STEP
            val a = path.at(t - HALF_CHORD_S)
            val b = path.at(t + HALF_CHORD_S)
            val h: Double
            if (a == null || b == null) {
                h = if (last.isNaN()) 0.0 else last
            } else {
                val dx = b[0] - a[0]
                val dy = b[1] - a[1]
                moving[i] = hypot(dx, dy) / (2 * HALF_CHORD_S) > MIN_SPEED_MPS
                h = when {
                    !moving[i] && !last.isNaN() -> last // parado o rumo é só ruído
                    last.isNaN() -> atan2(dx, dy)
                    else -> last + wrap(atan2(dx, dy) - last)
                }
            }
            heading[i] = h
            last = h
        }

        val cost = DoubleArray(2 * pad + 1) { s -> cost(r, heading, moving, s) }
        var best = -1
        for (i in cost.indices) if (!cost[i].isNaN() && (best < 0 || cost[i] < cost[best])) best = i
        if (best < 0) return null
        val near = (NEAR_S / STEP).toInt()
        var second = Double.NaN
        var others = 0
        for (i in cost.indices) {
            if (cost[i].isNaN() || abs(i - best) <= near) continue
            others++
            if (second.isNaN() || cost[i] < second) second = cost[i]
        }
        // Sem comparação suficiente, ou com o melhor na borda da busca, não há como confiar.
        val comparable = others >= pad / 2 && best > 0 && best < cost.size - 1
        val rms = Math.toDegrees(cost[best])
        val ratio = if (second.isNaN()) 0.0 else second / cost[best].coerceAtLeast(1e-6)
        val confidence = when {
            !comparable || rms > maxOf(MAX_RMS_DEG, amplitude * MAX_RMS_FRACTION) -> Confidence.NONE
            ratio >= RELIABLE_RATIO -> Confidence.RELIABLE
            ratio >= LIKELY_RATIO -> Confidence.LIKELY
            else -> Confidence.NONE
        }
        return Result(((best - pad) * STEP * 1000).toLong(), rms, ratio, confidence)
    }

    /** Desvio (rad, RMS) entre giro e rumo com o atraso [shift], tirando a constante e a deriva do giroscópio. */
    private fun cost(r: DoubleArray, heading: DoubleArray, moving: BooleanArray, shift: Int): Double {
        var w = 0
        var sum = 0.0
        var sumT = 0.0
        for (i in r.indices) if (moving[i + shift]) {
            w++
            sum += r[i] - heading[i + shift]
            sumT += i
        }
        if (w < r.size * MIN_MOVING) return Double.NaN
        val mean = sum / w
        val meanT = sumT / w
        var et = 0.0
        var tt = 0.0
        for (i in r.indices) if (moving[i + shift]) {
            et += (r[i] - heading[i + shift] - mean) * (i - meanT)
            tt += (i - meanT) * (i - meanT)
        }
        val limit = MAX_DRIFT * STEP
        val slope = if (tt > 0) (et / tt).coerceIn(-limit, limit) else 0.0
        var sq = 0.0
        for (i in r.indices) if (moving[i + shift]) {
            val e = r[i] - heading[i + shift] - mean - slope * (i - meanT)
            sq += e * e
        }
        return sqrt(sq / w)
    }

    private fun smooth(v: DoubleArray): DoubleArray {
        val half = SMOOTH_STEPS / 2
        return DoubleArray(v.size) { i ->
            var s = 0.0
            for (j in i - half..i + half) s += v[j.coerceIn(0, v.size - 1)]
            s / SMOOTH_STEPS
        }
    }

    private fun bestWindow(v: DoubleArray, len: Int): Int {
        var best = 0
        var bestAmp = -1.0
        var i = 0
        while (i + len <= v.size) {
            var lo = Double.MAX_VALUE
            var hi = -Double.MAX_VALUE
            for (j in i until i + len) {
                lo = minOf(lo, v[j])
                hi = maxOf(hi, v[j])
            }
            if (hi - lo > bestAmp) {
                bestAmp = hi - lo
                best = i
            }
            i += maxOf(1, len / 4)
        }
        return best
    }

    private fun wrap(a: Double): Double {
        var x = a
        while (x > PI) x -= 2 * PI
        while (x < -PI) x += 2 * PI
        return x
    }

    /** Posição em metros (leste, norte) por interpolação cúbica, que acompanha a curva entre pontos distantes. */
    private class Path(p: TrackPositions) {
        private val t = DoubleArray(p.epochMs.size) { p.epochMs[it] / 1000.0 }
        private val x: DoubleArray
        private val y: DoubleArray

        init {
            val lat0 = p.lat.average()
            val k = METERS_PER_DEG * cos(Math.toRadians(lat0))
            x = DoubleArray(t.size) { (p.lon[it] - p.lon[0]) * k }
            y = DoubleArray(t.size) { (p.lat[it] - lat0) * METERS_PER_DEG }
        }

        fun at(time: Double): DoubleArray? {
            if (time < t.first() || time > t.last()) return null
            var lo = 0
            var hi = t.size - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (t[mid] <= time) lo = mid else hi = mid - 1
            }
            val i = lo.coerceAtMost(t.size - 2)
            val h = t[i + 1] - t[i]
            if (h > MAX_GAP_S) return doubleArrayOf(x[i], y[i]) // parada
            val u = (time - t[i]) / h
            return doubleArrayOf(cubic(x, i, h, u), cubic(y, i, h, u))
        }

        private fun slope(v: DoubleArray, i: Int): Double {
            val a = (i - 1).coerceAtLeast(0)
            val b = (i + 1).coerceAtMost(t.size - 1)
            return (v[b] - v[a]) / (t[b] - t[a])
        }

        private fun cubic(v: DoubleArray, i: Int, h: Double, u: Double): Double {
            val u2 = u * u
            val u3 = u2 * u
            return (2 * u3 - 3 * u2 + 1) * v[i] + (u3 - 2 * u2 + u) * h * slope(v, i) +
                (-2 * u3 + 3 * u2) * v[i + 1] + (u3 - u2) * h * slope(v, i + 1)
        }
    }

    private const val METERS_PER_DEG = 111_195.0
}
