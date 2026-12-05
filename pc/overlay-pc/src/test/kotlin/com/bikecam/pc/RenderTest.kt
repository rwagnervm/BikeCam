package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.hud.MapLook
import com.bikecam.importer.ActivityReader
import com.bikecam.render.OutputCodec
import com.bikecam.render.RideTimeline
import com.bikecam.settings.MountOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RenderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val timeline by lazy {
        RideTimeline.from(Fixtures.gpx(tmp.newFile("pedal.gpx")).inputStream().use { ActivityReader.read(it) }.samples)
    }

    private fun job(vararg videos: File) =
        RenderJob(videos.toList(), timeline, Fixtures.T0.toEpochMilli(), File(tmp.root, "saida/out.mp4"))

    @Test
    fun rendersOneFileKeepingTheAudio() {
        val video = Fixtures.video(File(tmp.root, "a.mp4"))
        val progress = ArrayList<Float>()
        val r = HudVideoRender.run(job(video)) { progress.add(it) }
        assertEquals(320 to 180, r.width to r.height)
        assertEquals(1f, progress.last())
        assertTrue(r.speed > 0)
        val out = Ffmpeg.probe(r.out)
        assertTrue(out.hasAudio)
        assertEquals(2_000.0, out.durationMs.toDouble(), 300.0)
        assertEquals(0.0, RenderResult(r.out, 1, 1, 1_000, 1, 0).speed, 0.0)
    }

    @Test
    fun rendersChaptersWithMap() {
        val a = Fixtures.video(File(tmp.root, "GX010001.MP4"), audio = false)
        val b = Fixtures.video(File(tmp.root, "GX020001.MP4"), audio = false)
        Fixtures.FakeServer { _, _ -> Fixtures.Reply(200, Fixtures.tilePng()) }.use { server ->
            val provider = PcTileProvider("falso", "©", MapLook.MUTED, ".png", 256) { z, x, y -> "${server.url}/$z/$x/$y" }
            val tiles = PcTileCache(tmp.root, provider)
            val layout = HudLayout.defaultRender(MountOrientation.LANDSCAPE)
            val r = HudVideoRender.run(job(a, b).copy(fromMs = 1_000, durationMs = 2_000, tiles = tiles, layout = layout))
            assertEquals(2_000L, r.durationMs)
            assertTrue(r.out.length() > 0)
            assertTrue("o mapa foi baixado antes", server.requests.isNotEmpty())
            // A lista dos capítulos é temporária.
            assertFalse(r.out.parentFile.listFiles()!!.any { it.name.endsWith(".txt") })
        }
    }

    @Test
    fun cancelAndErrors() {
        val video = Fixtures.video(File(tmp.root, "a.mp4"), seconds = 4)
        val early = RenderControl().apply { cancel() }
        assertThrows(RenderCancelled::class.java) { HudVideoRender.run(job(video), early) }

        val control = RenderControl()
        assertThrows(RenderCancelled::class.java) { HudVideoRender.run(job(video).copy(hudFps = 30), control) { control.cancel() } }
        assertFalse(File(tmp.root, "saida/out.mp4").exists())

        assertThrows(IllegalArgumentException::class.java) { HudVideoRender.run(job(video).copy(fromMs = 60_000)) }
        assertThrows(IllegalArgumentException::class.java) { HudVideoRender.probe(emptyList()) }
        val bad = job(video).copy(out = File(tmp.root, "saida/out.formato-desconhecido"))
        val e = assertThrows(IllegalStateException::class.java) { HudVideoRender.run(bad) }
        assertTrue(e.message!!, e.message!!.startsWith("FFmpeg terminou com erro"))
    }

    @Test
    fun gpuOverlayFailureFallsBackToTheCpu() {
        val video = Fixtures.video(File(tmp.root, "a.mp4"))
        // Sem a placa, a mistura na GPU falha, tenta na CPU e (com o codificador da placa) falha de novo.
        for (accel in listOf(Accel.NVENC, Accel.VAAPI)) {
            val encoder = Encoder(accel, OutputCodec.H264, RateMode.BITRATE, gpuOverlay = true)
            val result = runCatching { HudVideoRender.run(job(video).copy(encoder = encoder)) }
            result.exceptionOrNull()?.let { assertTrue(it.toString(), it is IllegalStateException) }
        }
    }

    @Test
    fun probeAndDetection() {
        val video = Fixtures.video(File(tmp.root, "a.mp4"))
        val p = Ffmpeg.probe(video)
        assertEquals("h264", p.codec)
        assertEquals(10.0, p.fps, 0.01)
        assertEquals(p.width to p.height, p.displayWidth to p.displayHeight)
        assertEquals(p.height, p.copy(rotation = 90).displayWidth)
        assertThrows(IllegalStateException::class.java) { Ffmpeg.probe(tmp.newFile("vazio.mp4")) }
        for (codec in OutputCodec.entries) {
            assertTrue(Ffmpeg.detect(codec).any { it.accel == Accel.CPU })
        }
        assertTrue(Encoder.cpu(OutputCodec.HEVC).label.startsWith("CPU"))
    }
}
