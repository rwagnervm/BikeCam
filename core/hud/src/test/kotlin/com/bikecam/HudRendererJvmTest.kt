package com.bikecam

import com.bikecam.hud.HudCanvas
import com.bikecam.hud.HudImage
import com.bikecam.hud.HudPath
import com.bikecam.hud.HudPreset
import com.bikecam.hud.HudRect
import com.bikecam.hud.HudRenderer
import com.bikecam.hud.HudWidget
import com.bikecam.hud.MapLook
import com.bikecam.hud.TextAlign
import com.bikecam.hud.TileSource
import com.bikecam.settings.MountOrientation
import com.bikecam.telemetry.TelemetrySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** O renderizador roda fora do Android (base do app de computador), sobre qualquer [HudCanvas]. */
class HudRendererJvmTest {
    /** Canvas falso: fonte de largura fixa, registra textos e conta save/restore. */
    private class FakeCanvas : HudCanvas {
        val texts = ArrayList<String>()
        var depth = 0
        var maxDepth = 0
        var tiles = 0
        override fun save() { depth++; maxDepth = maxOf(maxDepth, depth) }
        override fun restore() { depth-- }
        override fun rotate(degrees: Float, px: Float, py: Float) {}
        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {}
        override fun clipRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {}
        override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, color: Int) {}
        override fun fillRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int) {}
        override fun fillCircle(cx: Float, cy: Float, radius: Float, color: Int) {}
        override fun fillPath(path: HudPath, color: Int) {}
        override fun strokePath(path: HudPath, width: Float, color: Int) {}
        override fun strokeLine(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, color: Int) {}
        override fun strokeArc(left: Float, top: Float, right: Float, bottom: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int) {}
        override fun textWidth(text: String, size: Float) = text.length * size * 0.5f
        override fun digitHeight(size: Float) = size * 0.7f
        override fun drawText(
            text: String, x: Float, baseline: Float, size: Float, align: TextAlign, color: Int,
            shadowRadius: Float, shadowDy: Float, shadowColor: Int,
        ) { texts += text }
        override fun drawMapTile(
            image: HudImage, srcLeft: Int, srcTop: Int, srcRight: Int, srcBottom: Int,
            dstLeft: Float, dstTop: Float, dstRight: Float, dstBottom: Float, look: MapLook,
        ) { tiles++ }
    }

    private object Tile : HudImage {
        override val width = 256
        override val height = 256
    }

    private val snapshot = TelemetrySnapshot(
        epochMs = 1_795_290_755_000L, speedMps = 6.5f, avgSpeedMps = 5f, distanceM = 12_345.0,
        heartRateBpm = 142, cadenceRpm = 88, altitudeM = 812.0, gradePercent = 4.2f,
        latitude = -15.79, longitude = -47.88, headingDeg = 30f, powerW = 210, temperatureC = 27f,
        hrConnected = true, cscConnected = true,
    )

    @Test fun drawsEveryPresetInsideTheFrame() {
        for (preset in HudPreset.entries) for (o in MountOrientation.entries) {
            val (w, h) = if (o == MountOrientation.LANDSCAPE) 1920f to 1080f else 1080f to 1920f
            val c = FakeCanvas()
            val bounds = HashMap<HudWidget, HudRect>()
            val layout = preset.render(o)
            HudRenderer().draw(c, w, h, snapshot, layout, bounds)
            assertEquals("$preset $o: save/restore equilibrados", 0, c.depth)
            assertEquals(layout.placements.filter { it.enabled }.map { it.widget }.toSet(), bounds.keys)
            for ((widget, r) in bounds) {
                assertTrue("$preset $o $widget fora do quadro: $r", r.left >= 0f && r.top >= 0f && r.right <= w + 0.01f && r.bottom <= h + 0.01f)
            }
        }
    }

    @Test fun valuesAreFormatted() {
        val c = FakeCanvas()
        HudRenderer().draw(c, 1920f, 1080f, snapshot, HudPreset.COLUMN.render(MountOrientation.LANDSCAPE))
        assertTrue(c.texts.toString(), "23.4" in c.texts) // 6,5 m/s
        assertTrue(c.texts.toString(), "142" in c.texts)
        assertTrue(c.texts.toString(), "+4.2%" in c.texts)
    }

    @Test fun mapUsesTilesFromTheSource() {
        val tiles = object : TileSource {
            override fun tile(z: Int, x: Int, y: Int): HudImage = Tile
        }
        val c = FakeCanvas()
        HudRenderer(tiles).draw(c, 1920f, 1080f, snapshot, HudPreset.COLUMN.live(MountOrientation.LANDSCAPE))
        assertTrue("mini-mapa sem tiles", c.tiles > 0)
        // O crédito do mapa está desligado por enquanto (pedido do usuário).
        assertTrue(c.texts.toString(), c.texts.none { "OpenStreetMap" in it || "MapTiler" in it })
    }
}
