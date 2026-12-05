package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.importer.ActivitySample
import com.bikecam.render.OutputCodec
import com.bikecam.render.RideTimeline
import com.bikecam.settings.MountOrientation
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

class OverlayPcTest {
    private val t0 = 1_795_290_755_000L
    private val timeline = RideTimeline.from(
        (0 until 600).map { i ->
            val a = i / 100.0
            ActivitySample(t0 + i * 1000L, -15.79 + 0.01 * sin(a), -47.88 + 0.01 * cos(a), 300.0 + 20 * sin(3 * a), 8f, i * 8.0, 130, 85, 210)
        },
    )
    private val probe4k = VideoProbe(3840, 2160, 29.97, 120_000, "hevc", hasAudio = true, rotation = 0)

    private fun job(encoder: Encoder, fromMs: Long = 0) =
        RenderJob(listOf(File("GX010001.MP4")), timeline, t0, File("out.mp4"), fromMs = fromMs, encoder = encoder)

    @Test
    fun cpuOverlayCommand() {
        val cmd = HudVideoRender.command(job(Encoder.cpu(OutputCodec.H264), fromMs = 5_000), probe4k, 1920, 1080, 60_000, 15_000_000)
        val line = cmd.joinToString(" ")
        assertTrue(line, line.contains("-ss 5.000 -t 60.000 -i GX010001.MP4"))
        assertTrue(line, line.contains("-f rawvideo -pix_fmt bgra -s 1920x1080 -framerate 10 -i pipe:0"))
        assertTrue(line, line.contains("scale=1920:1080:flags=bicubic,setsar=1[base]"))
        assertTrue(line, line.contains("overlay=alpha=premultiplied:eof_action=repeat:format=auto,format=yuv420p[out]"))
        assertTrue(line, line.contains("-map 0:a:0 -c:a copy"))
        assertTrue(line, line.contains("-c:v libx264 -preset medium -b:v 15000000"))
    }

    @Test
    fun chaptersUseConcat() {
        val j = job(Encoder.cpu(OutputCodec.H264)).copy(videos = listOf(File("GX010001.MP4"), File("GX020001.MP4")))
        val line = HudVideoRender.command(j, probe4k, 3840, 2160, 60_000, 15_000_000, File("/saida/.x.capitulos.txt")).joinToString(" ")
        assertTrue(line, line.contains("-t 60.000 -f concat -safe 0 -i /saida/.x.capitulos.txt"))
    }

    @Test
    fun gpuOverlayKeepsFramesOnTheCard() {
        val enc = Encoder(Accel.VAAPI, OutputCodec.H264, RateMode.BITRATE, gpuOverlay = true)
        val line = HudVideoRender.command(job(enc), probe4k, 1920, 1080, 60_000, 15_000_000).joinToString(" ")
        assertTrue(line, line.contains("-hwaccel vaapi -hwaccel_device va -filter_hw_device va -hwaccel_output_format vaapi"))
        assertTrue(line, line.contains("[0:v]scale_vaapi=w=1920:h=1080:format=nv12[base];[1:v]format=bgra,hwupload[hud];[base][hud]overlay_vaapi=eof_action=repeat[out]"))
        assertFalse(line, line.contains("overlay=alpha"))
        // Mesmo tamanho: o filtro fica, para converter os 10 bits da GoPro em 8 (o H.264 da GPU só aceita 8).
        val same = HudVideoRender.command(job(enc), probe4k, 3840, 2160, 60_000, 15_000_000).joinToString(" ")
        assertTrue(same, same.contains("[0:v]scale_vaapi=w=3840:h=2160:format=nv12[base]"))
        // GoPro de cabeça para baixo (rotação 180 nos metadados): gira na GPU antes de misturar.
        val upsideDown = HudVideoRender.command(job(enc), probe4k.copy(rotation = 180), 3840, 2160, 60_000, 15_000_000).joinToString(" ")
        assertTrue(upsideDown, upsideDown.contains("[0:v]transpose_vaapi=dir=reversal,scale_vaapi=w=3840:h=2160:format=nv12[base]"))
        val portrait = HudVideoRender.command(job(enc), probe4k.copy(rotation = 270), 1080, 1920, 60_000, 15_000_000).joinToString(" ")
        assertTrue(portrait, portrait.contains("[0:v]transpose_vaapi=dir=clock,scale_vaapi=w=1080:h=1920"))
    }

    @Test
    fun gpuPaddingIsCroppedInTheBitstream() {
        val enc = Encoder(Accel.NVENC, OutputCodec.HEVC, RateMode.BITRATE, gpuOverlay = true)
        val line = HudVideoRender.command(job(enc), probe4k, 3840, 2160, 60_000, 15_000_000, crop = 0 to 16).joinToString(" ")
        assertTrue(line, line.contains("-bsf:v hevc_metadata=crop_right=0:crop_bottom=16"))
        assertFalse(HudVideoRender.command(job(enc), probe4k, 3840, 2160, 60_000, 15_000_000).contains("-bsf:v"))
    }

    @Test
    fun rateModes() {
        val cqp = Accel.VAAPI.encodeArgs(OutputCodec.H264, 8_000_000, RateMode.LOW_POWER_CQP)
        assertEquals(listOf("-c:v", "h264_vaapi", "-low_power", "1", "-rc_mode", "CQP", "-qp", "22"), cqp)
        val hevc = Accel.NVENC.encodeArgs(OutputCodec.HEVC, 8_000_000)
        assertTrue(hevc.toString(), hevc.containsAll(listOf("hevc_nvenc", "-b:v", "8000000", "-tag:v", "hvc1")))
    }

    @Test
    fun skiaDrawsTheHud() {
        val surface = Surface.makeRasterN32Premul(640, 360)
        surface.canvas.clear(0)
        SkiaHudRenderer().draw(surface.canvas, 640f, 360f, timeline.snapshotAt(t0 + 300_000), HudLayout.defaultRender(MountOrientation.LANDSCAPE))
        val px = surface.makeImageSnapshot().peekPixels()!!
        var opaque = 0
        for (y in 0 until 360 step 2) for (x in 0 until 640 step 2) if ((px.getColor(x, y) ushr 24) > 0) opaque++
        // O HUD cobre uma parte pequena do quadro: mais que nada, bem menos que tudo.
        assertTrue("pixels do HUD: $opaque", opaque in 500..30_000)
    }
}
