package com.bikecam

import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudWidget
import com.bikecam.settings.MountOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudLayoutTest {
    @Test fun encodeDecodeRoundTrip() {
        val original = HudLayout.default(MountOrientation.LANDSCAPE)
            .update(HudWidget.SPEED) { it.copy(x = 0.3f, y = 0.4f, scale = 2f) }
            .update(HudWidget.CLOCK) { it.copy(enabled = false) }
        val decoded = HudLayout.decode(original.encode(), MountOrientation.LANDSCAPE)
        assertEquals(original, decoded)
    }

    @Test fun legacyCompassIsDroppedAndMapIsAdded() {
        val legacy = "SPEED,1,0.1,0.9,1.5;HEADING,1,0.5,0.1,0.9"
        val layout = HudLayout.decode(legacy, MountOrientation.PORTRAIT)
        assertNull(layout.placements.firstOrNull { it.widget.name == "HEADING" })
        assertEquals(0.1f, layout[HudWidget.SPEED]!!.x)
        assertNotNull(layout[HudWidget.MAP])
        assertEquals(HudWidget.entries.size, layout.placements.size)
    }

    @Test fun garbageFallsBackToDefault() {
        assertEquals(HudLayout.default(MountOrientation.LANDSCAPE), HudLayout.decode("lixo;;x,y", MountOrientation.LANDSCAPE))
        assertEquals(HudLayout.default(MountOrientation.LANDSCAPE), HudLayout.decode(null, MountOrientation.LANDSCAPE))
    }

    @Test fun valuesAreClamped() {
        val layout = HudLayout.decode("SPEED,1,7,-3,99", MountOrientation.LANDSCAPE)
        val p = layout[HudWidget.SPEED]!!
        assertEquals(1f, p.x)
        assertEquals(0f, p.y)
        assertEquals(HudLayout.MAX_SCALE, p.scale)
    }

    @Test fun defaultsHaveNoCompassAndShowMapAndGrade() {
        for (o in MountOrientation.entries) {
            val d = HudLayout.default(o)
            assertTrue(d[HudWidget.MAP]!!.enabled)
            assertTrue(d[HudWidget.GRADE]!!.enabled)
            assertTrue(d[HudWidget.ELEVATION_GAIN]!!.enabled)
            assertEquals(HudWidget.entries.size, d.placements.size)
        }
    }
}
