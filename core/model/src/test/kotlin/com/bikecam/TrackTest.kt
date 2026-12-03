package com.bikecam

import com.bikecam.hud.Mercator
import com.bikecam.hud.TrackBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackTest {
    @Test fun mercatorBasics() {
        assertEquals(0.5, Mercator.x(0.0), 1e-12)
        assertEquals(0.5, Mercator.y(0.0), 1e-12)
        assertTrue(Mercator.y(45.0) < 0.5) // norte fica para cima (y menor)
        assertEquals(Mercator.EARTH_CIRCUMFERENCE_M, Mercator.metersPerUnit(0.0), 1e-6)
    }

    @Test fun pointsCloserThanSpacingAreSkipped() {
        val t = TrackBuilder(minSpacingM = 5.0)
        val metersToDeg = 1.0 / 111_320.0
        assertTrue(t.add(-15.0, -47.0))
        assertFalse(t.add(-15.0 + 2 * metersToDeg, -47.0))
        assertTrue(t.add(-15.0 + 10 * metersToDeg, -47.0))
        assertEquals(2, t.path.count)
    }

    @Test fun oldViewsStayValidWhileTrackGrows() {
        val t = TrackBuilder(minSpacingM = 0.0)
        repeat(10) { t.add(-15.0 + it * 0.001, -47.0) }
        val view = t.path
        val lastY = view.y(9)
        repeat(10_000) { t.add(-14.0 + it * 0.001, -47.0) } // força o array a crescer várias vezes
        assertEquals(10, view.count)
        assertEquals(lastY, view.y(9), 0.0)
        assertEquals(10_010, t.path.count)
        t.reset()
        assertEquals(0, t.path.count)
        assertEquals(lastY, view.y(9), 0.0)
    }
}
