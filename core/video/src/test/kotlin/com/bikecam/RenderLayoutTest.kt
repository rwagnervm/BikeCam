package com.bikecam

import com.bikecam.hud.ElevationProfile
import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudPreset
import com.bikecam.hud.HudStyle
import com.bikecam.hud.HudTheme
import com.bikecam.hud.HudWidget
import com.bikecam.importer.ActivitySample
import com.bikecam.render.RideTimeline
import com.bikecam.settings.MountOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderLayoutTest {
    private val renderOnly = HudWidget.entries.filter { it.renderOnly }

    @Test
    fun liveDefaultsKeepRenderOnlyWidgetsOff() {
        for (o in MountOrientation.entries) {
            val live = HudLayout.default(o)
            assertEquals(HudWidget.entries.size, live.placements.size)
            for (w in renderOnly) assertFalse(live[w]!!.enabled)
            val render = HudLayout.defaultRender(o)
            for (w in renderOnly) assertTrue(render[w]!!.enabled)
            // Os demais mostradores ficam onde estavam no layout ao vivo.
            for (w in HudWidget.entries.filterNot { it.renderOnly }) assertEquals(live[w], render[w])
        }
    }

    @Test
    fun oldSavedLayoutGetsNewWidgetsFromTheGivenDefault() {
        val old = "SPEED,1,0.1,0.2,1.0;MAP,0,0.5,0.5,1.0"
        val live = HudLayout.decode(old, MountOrientation.LANDSCAPE)
        assertFalse(live[HudWidget.POWER]!!.enabled)
        val render = HudLayout.decode(old, HudLayout.defaultRender(MountOrientation.LANDSCAPE))
        assertTrue(render[HudWidget.POWER]!!.enabled)
        assertEquals(0.1f, render[HudWidget.SPEED]!!.x)
        assertFalse(render[HudWidget.MAP]!!.enabled)
    }

    @Test
    fun jsonRoundTrip() {
        val original = HudLayout.defaultRender(MountOrientation.LANDSCAPE)
            .update(HudWidget.SPEED) { it.copy(x = 0.25f, y = 0.75f, scale = 1.8f) }
            .update(HudWidget.CLOCK) { it.copy(enabled = false) }
        val json = original.toJson(MountOrientation.LANDSCAPE)
        assertTrue(json.contains("\"bikecam_layout\": 1"))
        val back = HudLayout.fromJson(json, HudLayout.defaultRender(MountOrientation.LANDSCAPE))!!
        assertEquals(original.placements.sortedBy { it.widget }, back.placements.sortedBy { it.widget })
    }

    @Test
    fun stylesAndThemeSurviveBothFormats() {
        for (preset in HudPreset.entries) for (o in MountOrientation.entries) {
            val original = preset.render(o)
            assertEquals(original, HudLayout.decode(original.encode(), HudLayout.defaultRender(o)))
            val back = HudLayout.fromJson(original.toJson(o), HudLayout.defaultRender(o))!!
            assertEquals(original.theme, back.theme)
            assertEquals(original.placements.map { it.widget to it.style }, back.placements.map { it.widget to it.style })
        }
    }

    @Test
    fun oldLayoutsAndUnsupportedStylesFallBackToTheWidgetDefault() {
        val l = HudLayout.decode("THEME,ROXO;SPEED,1,0.1,0.2,1.0;MAP,1,0.5,0.5,1.0,GAUGE;CADENCE,1,0.5,0.5,1.0,ARC", MountOrientation.LANDSCAPE)
        assertEquals(HudTheme.WHITE, l.theme)
        assertEquals(HudStyle.NUMBER, l[HudWidget.SPEED]!!.style)
        assertEquals(HudStyle.ROUND, l[HudWidget.MAP]!!.style)
        assertEquals(HudStyle.ARC, l[HudWidget.CADENCE]!!.style)
    }

    @Test
    fun presetsCoverEveryWidgetWithAStyleItSupports() {
        for (preset in HudPreset.entries) for (o in MountOrientation.entries) {
            for (l in listOf(preset.live(o), preset.render(o))) {
                assertEquals(HudWidget.entries.toSet(), l.placements.map { it.widget }.toSet())
                assertEquals(HudWidget.entries.size, l.placements.size)
                for (p in l.placements) assertTrue("$preset $o ${p.widget}", p.style in p.widget.styles)
            }
            assertTrue(preset.live(o)[HudWidget.MAP]!!.enabled)
            for (w in renderOnly) assertFalse(preset.live(o)[w]!!.enabled)
        }
    }

    @Test
    fun jsonImportIsTolerant() {
        val default = HudLayout.defaultRender(MountOrientation.LANDSCAPE)
        // Campos fora de ordem, mostrador desconhecido, valores fora da faixa e mostradores ausentes.
        val json = """{"bikecam_layout":1,"widgets":[
            {"x":2.0,"widget":"SPEED","scale":9,"y":-1,"enabled":true},
            {"widget":"COMPASS","enabled":true,"x":0.5,"y":0.5,"scale":1}]}"""
        val l = HudLayout.fromJson(json, default)!!
        val speed = l[HudWidget.SPEED]!!
        assertEquals(1f, speed.x)
        assertEquals(0f, speed.y)
        assertEquals(HudLayout.MAX_SCALE, speed.scale)
        assertEquals(default[HudWidget.MAP], l[HudWidget.MAP])
        assertEquals(HudWidget.entries.size, l.placements.size)
        assertNull(HudLayout.fromJson("""{"widgets":[]}""", default))
        assertNull(HudLayout.fromJson("""{"bikecam_layout":1,"widgets":[]}""", default))
    }

    @Test
    fun onlyAvailableHidesWidgetsWithoutData() {
        val l = HudLayout.defaultRender(MountOrientation.LANDSCAPE).onlyAvailable(setOf(HudWidget.SPEED, HudWidget.MAP))
        assertEquals(setOf(HudWidget.SPEED, HudWidget.MAP), l.placements.filter { it.enabled }.map { it.widget }.toSet())
    }

    @Test
    fun elevationProfileResamples() {
        val p = ElevationProfile.from(doubleArrayOf(100.0, 200.0, 1100.0), doubleArrayOf(10.0, 20.0, 20.0))!!
        assertEquals(ElevationProfile.POINTS, p.size)
        assertEquals(10f, p.minAltitudeM)
        assertEquals(20f, p.maxAltitudeM)
        assertEquals(10f, p.altitude(0))
        assertEquals(20f, p.altitude(p.size - 1))
        assertEquals(0f, p.fraction(50.0))
        assertEquals(0.5f, p.fraction(600.0), 1e-6f)
        assertEquals(1f, p.fraction(5000.0))
        assertNull(ElevationProfile.from(doubleArrayOf(1.0), doubleArrayOf(1.0)))
    }

    @Test
    fun timelineAvailability() {
        val t0 = 1_795_290_755_000L
        val samples = (0 until 10).map { i ->
            ActivitySample(t0 + i * 1000L, -15.79 + i * 5e-5, -47.88, 300.0 + i, 5f, i * 5.0, heartRateBpm = 120, powerW = 200)
        }
        val tl = RideTimeline.from(samples)
        val a = tl.availableWidgets()
        assertTrue(HudWidget.HEART_RATE in a && HudWidget.POWER in a && HudWidget.ELEVATION_PROFILE in a && HudWidget.MAP in a)
        assertFalse(HudWidget.CADENCE in a || HudWidget.TEMPERATURE in a)
        assertNotNull(tl.snapshotAt(t0 + 4_500).elevationProfile)
        assertEquals(200, tl.snapshotAt(t0 + 4_500).powerW)
    }
}
