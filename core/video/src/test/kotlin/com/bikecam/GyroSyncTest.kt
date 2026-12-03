package com.bikecam

import com.bikecam.render.GoProMotion
import com.bikecam.render.GyroSync
import com.bikecam.render.Mp4Metadata
import com.bikecam.render.TrackPositions
import com.bikecam.render.YawTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class GyroSyncTest {
    private val t0 = 1_800_000_000L

    /** Curvas em instantes irregulares, para só um atraso servir. */
    private fun heading(t: Double): Double =
        listOf(40.0 to 0.9, 90.0 to -1.2, 125.0 to 0.5, 170.0 to 1.4, 260.0 to -0.8, 300.0 to 1.1, 420.0 to -1.5)
            .sumOf { (at, turn) -> turn / (1 + exp(-(t - at) / 2.5)) }

    private fun track(stepS: Int, straight: Boolean = false): TrackPositions {
        val n = 600 / stepS
        val ms = LongArray(n)
        val lat = DoubleArray(n)
        val lon = DoubleArray(n)
        var x = 0.0
        var y = 0.0
        var k = 0
        for (i in 0 until n) {
            ms[i] = (t0 + i * stepS) * 1000
            lat[i] = y / 111_195.0
            lon[i] = x / 111_195.0
            repeat(stepS * 10) {
                val h = if (straight) 0.3 else heading(k / 10.0)
                x += 0.6 * sin(h)
                y += 0.6 * cos(h)
                k++
            }
        }
        return TrackPositions(ms, lat, lon)
    }

    private fun video(startS: Double, seconds: Int, drift: Double = 0.0, straight: Boolean = false) =
        YawTrack(DoubleArray((seconds / YawTrack.STEP_S).toInt()) { i ->
            val t = i * YawTrack.STEP_S
            (if (straight) 0.0 else heading(startS + t)) + drift * t + 2.0
        })

    @Test
    fun findsClockError() {
        // O vídeo começa em t=140 s, mas o relógio da câmera diz 161 s (21 s adiantado).
        val r = GyroSync.estimate(video(140.0, 60, drift = 0.002), track(8), (t0 + 161) * 1000)!!
        assertEquals(GyroSync.Confidence.RELIABLE, r.confidence)
        assertTrue("achou ${r.offsetMs}", abs(r.offsetMs + 21_000) <= 1_500)
    }

    @Test
    fun usesTheWindowWithMostTurns() {
        val r = GyroSync.estimate(video(20.0, 480), track(8), (t0 + 10) * 1000)!!
        assertTrue("achou ${r.offsetMs}", abs(r.offsetMs - 10_000) <= 1_500)
    }

    @Test
    fun refusesWhenThereIsNothingToCompare() {
        assertNull("reta", GyroSync.estimate(video(140.0, 60, straight = true), track(8), (t0 + 161) * 1000))
        assertNull("curto", GyroSync.estimate(video(140.0, 20), track(8), (t0 + 161) * 1000))
        assertNull("fora da trilha", GyroSync.estimate(video(140.0, 60), track(8), (t0 + 90_000) * 1000))
        val r = GyroSync.estimate(video(140.0, 60), track(8, straight = true), (t0 + 161) * 1000)
        assertEquals("curva que a trilha não tem", GyroSync.Confidence.NONE, r!!.confidence)
    }

    private fun klv(key: String, type: Char, size: Int, count: Int, data: ByteArray): ByteArray {
        val pad = (4 - data.size % 4) % 4
        return ByteBuffer.allocate(8 + data.size + pad).put(key.toByteArray()).put(type.code.toByte()).put(size.toByte())
            .putShort(count.toShort()).put(data).array()
    }

    private fun vectors(vararg v: Triple<Int, Int, Int>): ByteArray {
        val b = ByteBuffer.allocate(v.size * 6)
        v.forEach { b.putShort(it.first.toShort()).putShort(it.second.toShort()).putShort(it.third.toShort()) }
        return b.array()
    }

    /** Um segundo com a câmera de pé (gravidade em −X, como na HERO11 Mini) girando 0,5 rad/s. */
    private fun payload(): ByteArray {
        fun scal(v: Int) = klv("SCAL", 's', 2, 1, ByteBuffer.allocate(2).putShort(v.toShort()).array())
        val gyroBody = scal(1000) + klv("GYRO", 's', 6, 4, vectors(*Array(4) { Triple(500, 0, 0) }))
        val acclBody = scal(100) + klv("ACCL", 's', 6, 3, vectors(Triple(-981, 0, 0), Triple(-981, 0, 0), Triple(-981, 0, 0)))
        val body = klv("STRM", '\u0000', 1, gyroBody.size, gyroBody) + klv("STRM", '\u0000', 1, acclBody.size, acclBody)
        return klv("DEVC", '\u0000', 1, body.size, body)
    }

    @Test
    fun readsGpmf() {
        val y = GoProMotion.fromPayloads((0 until 10).map { Triple(it.toDouble(), 1.0, ByteBuffer.wrap(payload())) })!!
        assertEquals(10.0, y.durationS, 1e-9)
        // Giro positivo em X com "cima" = −X: horário, então o rumo cresce 0,5 rad/s.
        assertEquals(5.0, y.yaw.last(), 1e-6)
        assertNull(GoProMotion.fromPayloads(emptyList()))
        val truncated = ByteBuffer.wrap(payload().copyOf(40))
        assertNull(GoProMotion.fromPayloads(listOf(Triple(0.0, 1.0, truncated))))
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        val b = ByteBuffer.allocate(size).putInt(size).put(type.toByteArray())
        parts.forEach { b.put(it) }
        return b.array()
    }

    private fun ints(vararg v: Int): ByteArray = ByteBuffer.allocate(v.size * 4).also { b -> v.forEach { b.putInt(it) } }.array()

    /** MP4 mínimo: 3 blocos gpmd em 2 pedaços (2 + 1), 1 s cada. */
    @Test
    fun findsGpmfTrackInMp4() {
        val p = payload()
        val mdat = box("mdat", p, p, ByteArray(16), p)
        val stbl = box(
            "stbl",
            box("stsd", ints(0, 1, 16), "gpmd".toByteArray(), ByteArray(8)),
            box("stts", ints(0, 1, 3, 1000)),
            box("stsc", ints(0, 2, 1, 2, 1, 2, 1, 1)),
            box("stsz", ints(0, 0, 3, p.size, p.size, p.size)),
            box("stco", ints(0, 2, 8, 8 + 2 * p.size + 16)),
        )
        val moov = box("moov", box("trak", box("mdia", box("mdhd", ints(0, 0, 0, 1000, 3000, 0)), box("minf", stbl))))
        val f = File.createTempFile("gpmf", ".mp4")
        try {
            f.writeBytes(mdat + moov)
            RandomAccessFile(f, "r").use { raf ->
                val s = Mp4Metadata.gpmfSamples(raf.channel)
                assertEquals(listOf(0.0, 1.0, 2.0), s.map { it.startS })
                val y = GoProMotion.read(listOf(raf.channel to 3.0, raf.channel to 3.0))
                assertNotNull(y)
                assertEquals("dois capítulos em sequência", 6.0, y!!.durationS, 1e-9)
                assertEquals(3.0, y.yaw.last(), 1e-6)
            }
            f.writeBytes(mdat + box("moov", box("trak", ByteArray(0))))
            RandomAccessFile(f, "r").use { assertTrue(Mp4Metadata.gpmfSamples(it.channel).isEmpty()) }
        } finally {
            f.delete()
        }
    }
}
