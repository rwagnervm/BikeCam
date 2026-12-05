package com.bikecam.pc

import com.bikecam.hud.HudPreset
import com.bikecam.hud.HudTheme
import com.bikecam.hud.HudWidget
import com.bikecam.hud.MapBackground
import com.bikecam.importer.ActivitySample
import com.bikecam.settings.MountOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class WorkspaceTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var videos: File
    private lateinit var ws: Workspace

    @Before
    fun setUp() {
        videos = tmp.newFolder("videos")
        ws = Workspace(videos, tmp.newFolder("saida"), tmp.newFolder("dados"), null)
        ws.setLayout(HudPreset.COLUMN, null, MapBackground.NONE) // sem baixar mapa
    }

    private fun track() = Fixtures.gpx(File(videos, "pedal.gpx"))

    @Test
    fun listsChaptersAndTracks() {
        listOf("GX010001.MP4", "GX020001.MP4", "outro.mov", ".oculto.mp4", "nota.txt").forEach { File(videos, it).writeText("x") }
        track()
        ws.uploadTrack("../../mal?.gpx", Fixtures.gpx(tmp.newFile("a.gpx")).readBytes())
        val l = ws.list()
        assertTrue(l.recordings.toString(), listOf("GX010001.MP4", "GX020001.MP4") in l.recordings)
        assertEquals(2, l.recordings.size)
        assertEquals(listOf("enviado:mal_.gpx", "pedal.gpx"), l.tracks)
        ws.chooseTrack("enviado:mal_.gpx")
        assertEquals("mal_.gpx", ws.track!!.name)
        assertThrows(IllegalArgumentException::class.java) { ws.chooseTrack("enviado:../x.gpx") }
        assertThrows(IllegalArgumentException::class.java) { ws.input("../a.gpx") }
        assertThrows(IllegalArgumentException::class.java) { ws.input("nao-existe.mp4") }
    }

    @Test
    fun syncByCandidateAndClock() {
        assertNull(ws.startEpochMs)
        assertFalse(ws.syncByClock("12:00:00", 0))
        assertEquals("Escolha o vídeo primeiro.", ws.syncByGyro())
        track()
        ws.chooseTrack("pedal.gpx")
        assertEquals(Fixtures.T0.toEpochMilli(), ws.startEpochMs)
        assertFalse(ws.syncByClock("meio-dia", 0))

        Fixtures.video(File(videos, "GX010001.MP4"))
        ws.chooseRecording(listOf("GX010001.MP4"))
        assertTrue(ws.candidates.isNotEmpty())
        ws.setSync(99, 1_500)
        assertEquals(ws.candidates.size - 1, ws.candidateIndex)
        assertEquals(ws.candidates.last().epochMs + 1_500, ws.startEpochMs)
        ws.setSync(-1, 0)
        fun secondOfDay(epochMs: Long) = Instant.ofEpochMilli(epochMs).atZone(ws.zone).toLocalTime().toSecondOfDay()
        val clock = LocalTime.ofSecondOfDay(secondOfDay(ws.startEpochMs!! + 5_000).toLong())
        assertTrue(ws.syncByClock(clock.format(DateTimeFormatter.ISO_LOCAL_TIME), 1_000))
        assertEquals(clock.toSecondOfDay(), secondOfDay(ws.startEpochMs!! + 1_000))

        assertEquals("Este vídeo não tem os dados de giroscópio da GoPro.", ws.syncByGyro())
        val t0 = Fixtures.T0.toEpochMilli()
        ws.useTrack("sem GPS", "Strava", listOf(ActivitySample(t0), ActivitySample(t0 + 1_000)))
        assertEquals("A trilha não tem posição.", ws.syncByGyro())
    }

    @Test
    fun layoutEditingAndMap() {
        assertEquals(HudWidget.entries.size, ws.layout().placements.size)
        val edited = ws.layout().copy(placements = ws.layout().placements.take(1))
        ws.editLayout(edited)
        assertNotNull(ws.editedLayout)
        assertEquals("completa com os desligados", HudWidget.entries.size, ws.layout().placements.size)
        ws.setLayout(HudPreset.COLUMN, HudTheme.AMBER, MapBackground.NONE)
        assertNotNull("mudar só a cor mantém a edição", ws.editedLayout)
        assertEquals(HudTheme.AMBER, ws.layout().theme)
        ws.setLayout(HudPreset.GAUGES, null, MapBackground.SATELLITE)
        assertNull(ws.editedLayout)
        assertEquals("sem chave não há satélite", MapBackground.STREETS, ws.mapBackground)
        assertFalse(ws.satelliteAvailable)
        assertNotNull(ws.tiles())

        val json = ws.layout().toJson(MountOrientation.LANDSCAPE)
        ws.importLayout(json)
        assertNotNull(ws.editedLayout)
        assertThrows(IllegalArgumentException::class.java) { ws.importLayout("{}") }
        ws.editLayout(null)
        assertNull(ws.editedLayout)

        val sat = Workspace(videos, tmp.root, tmp.root, "chave")
        sat.setLayout(HudPreset.TRAIL, null, MapBackground.SATELLITE)
        assertEquals(MapBackground.SATELLITE, sat.mapBackground)
    }

    @Test
    fun previewAndHudImages() {
        assertThrows(IllegalStateException::class.java) { ws.preview(0, 320) }
        assertThrows(IllegalStateException::class.java) { ws.hudImage(0, 320, 180, null, false) }
        Fixtures.video(File(videos, "GX010001.MP4"))
        Fixtures.video(File(videos, "GX020001.MP4"))
        ws.chooseRecording(listOf("GX010001.MP4", "GX020001.MP4"))
        assertEquals(MountOrientation.LANDSCAPE, ws.recording!!.orientation)
        assertTrue("sem trilha, só o quadro", ws.preview(0, 320).isNotEmpty())
        assertTrue(ws.hudImage(0, 320, 180, null, false).second.isEmpty())

        track()
        ws.chooseTrack("pedal.gpx")
        ws.setLayout(HudPreset.COLUMN, HudTheme.RED, MapBackground.NONE)
        assertTrue("segundo capítulo", ws.preview(3_000, 321).isNotEmpty())
        val (png, bounds) = ws.hudImage(1_000, 640, 360, null, false)
        assertTrue(png.isNotEmpty())
        assertTrue(bounds.isNotEmpty())
        assertTrue(ws.hudImage(1_000, 640, 360, ws.layout(), true).second.isNotEmpty())
    }
}
