package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.settings.MountOrientation
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/** Os comandos que terminam bem; os erros encerram o processo, então não dá para testá-los aqui. */
class MainTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun run(vararg args: String): String {
        val old = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer, true, "UTF-8"))
        try {
            main(arrayOf(*args))
        } finally {
            System.setOut(old)
        }
        return buffer.toString("UTF-8")
    }

    @Test
    fun help() {
        assertTrue(run().contains("overlay-pc serve"))
        assertTrue(run("--help").contains("--hud-fps"))
    }

    @Test
    fun gpusRenderAndBench() {
        val video = Fixtures.video(File(tmp.root, "GX010001.MP4"))
        val track = Fixtures.gpx(File(tmp.root, "pedal.gpx"))
        assertTrue(run("gpus").contains("CPU (x264/x265)"))

        val out = run("render", "--video", video.path, "--track", track.path, "--accel", "cpu", "--map", "nenhum")
        assertTrue(out, out.contains("100%"))
        assertTrue(File(tmp.root, "render_GX010001.mp4").length() > 0)

        val layout = tmp.newFile("layout.json")
        layout.writeText(HudLayout.defaultRender(MountOrientation.LANDSCAPE).toJson(MountOrientation.LANDSCAPE))
        val options = run(
            "render", "--video", video.path, "--track", track.path, "--accel", "CPU", "--map", "satelite",
            "--codec", "hevc", "--res", "original", "--layout", layout.path, "--out", File(tmp.root, "x.mp4").path,
            "--from", "0,5", "--seconds", "1", "--start", "0", "--offset-ms", "7200000", "--hud-fps", "5",
        )
        assertTrue(options, options.contains("o vídeo começa fora da trilha"))
        assertTrue(options, options.contains("Satélite sem MAPTILER_KEY") || System.getenv("MAPTILER_KEY") != null)
        assertTrue(File(tmp.root, "x.mp4").length() > 0)

        // Vídeo sem metadado de hora: usa o início da trilha.
        val bare = Fixtures.video(File(tmp.root, "semhora.mp4"), created = null)
        val fallback = run(
            "bench", "--video", bare.path, "--track", track.path, "--accel", "cpu", "--map", "nenhum",
            "--start", "99", "--seconds", "1", "--out-dir", File(tmp.root, "bench").path,
        )
        assertTrue(fallback, fallback.contains("tempo real"))
        assertTrue(fallback, fallback.contains("usando o início da trilha"))
        val whole = run(
            "bench", "--video", video.path, "--track", track.path, "--accel", "cpu", "--map", "nenhum",
            "--out-dir", File(tmp.root, "bench").path,
        )
        assertTrue(whole, whole.contains("ok"))
    }

    @Test
    fun serveStartsThePage() {
        val out = run("serve", "--port", "0", "--videos", tmp.newFolder("v").path, "--saida", tmp.newFolder("s").path)
        assertTrue(out, out.contains("BikeCam Overlay PC em"))
    }
}
