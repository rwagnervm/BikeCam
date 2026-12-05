package com.bikecam.pc

import com.bikecam.render.OutputCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PreviewVideoTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun PreviewVideo.await(): PreviewVideo.Job {
        val job = current!!
        val limit = System.currentTimeMillis() + 60_000
        while (!job.done && System.currentTimeMillis() < limit) Thread.onSpinWait()
        assertTrue("prévia não terminou", job.done)
        return job
    }

    @Test
    fun makesALightCopyOnce() {
        val a = Fixtures.video(File(tmp.root, "GX010001.MP4"), size = "1920x1080", seconds = 1)
        val b = Fixtures.video(File(tmp.root, "GX020001.MP4"), size = "1920x1080", seconds = 1)
        val dir = tmp.newFolder("previas")
        // Cópias antigas: só as mais recentes ficam.
        repeat(7) { File(dir, "velha$it.mp4").apply { writeText("x"); setLastModified(1_000L * (it + 1)) } }
        val rec = Recording("GX010001", listOf(a, b))
        val preview = PreviewVideo(dir)
        assertNull(preview.fileFor(rec))
        preview.prepare(rec, null)
        val job = preview.await()
        assertNull(job.error)
        assertEquals(1f, job.progress)
        val file = preview.fileFor(rec)!!
        assertEquals(1280, Ffmpeg.probe(file).width)
        assertTrue(dir.listFiles { f -> f.name.startsWith("velha") }!!.size == 4)

        preview.prepare(rec, null)
        assertTrue("mesma gravação: não refaz", preview.current === job)
        val again = PreviewVideo(dir).apply { prepare(rec, null) }
        assertNotNull(again.fileFor(rec))
    }

    @Test
    fun gpuFailureUsesTheCpuAndBadInputReportsError() {
        val a = Fixtures.video(File(tmp.root, "a.mp4"), seconds = 1)
        val preview = PreviewVideo(tmp.newFolder("previas"))
        val rec = Recording("a", listOf(a))
        preview.prepare(rec, listOf(Encoder(Accel.NVENC, OutputCodec.H264, RateMode.BITRATE, gpuOverlay = true)))
        assertNull(preview.await().error)

        rec.probe // lido antes de estragar o arquivo
        a.writeText("não é vídeo")
        preview.prepare(rec, null)
        val job = preview.await()
        assertTrue(job.error, job.error!!.startsWith("Falha ao preparar a prévia"))
        assertNull(preview.fileFor(rec))
    }
}
