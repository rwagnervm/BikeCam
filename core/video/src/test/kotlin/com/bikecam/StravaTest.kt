package com.bikecam

import com.bikecam.importer.ActivitySample
import com.bikecam.render.RideTimeline
import com.bikecam.strava.StravaParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StravaTest {
    @Test
    fun listsOnlyActivitiesWithGps() {
        val list = StravaParser.activities(
            """[
            {"id":1,"name":"Pedalada","sport_type":"Ride","start_date":"2026-11-28T17:46:14Z","elapsed_time":21063,"distance":99233.1,"start_latlng":[-3.78,-38.55]},
            {"id":2,"name":"Musculação","sport_type":"WeightTraining","start_date":"2026-11-30T10:37:48Z","elapsed_time":4072,"distance":0,"start_latlng":[]},
            {"id":3,"name":"Natação","sport_type":"Swim","start_date":"2026-11-27T21:00:00Z","elapsed_time":3600,"distance":0,"start_latlng":null}]""",
        )
        assertEquals(listOf(1L), list.map { it.id })
        val a = list.single()
        assertEquals(1_795_887_974_000L, a.startEpochMs)
        assertTrue(a.coversAny(listOf(0L, a.startEpochMs + 60_000)))
        assertFalse(a.coversAny(listOf(a.startEpochMs - 1, a.endEpochMs + 1)))
    }

    @Test
    fun streamsBecomeSamples() {
        val s = StravaParser.samples(
            """{"time":{"data":[0,1,5]},"latlng":{"data":[[-3.7,-38.5],null,[-3.6,-38.4]]},"altitude":{"data":[40.6,null,41]},
            "heartrate":{"data":[104,105,106]},"cadence":{"data":[13,0,70]},"temp":{"data":[30,30,29]},"distance":{"data":[2.3,4.6,20]}}""",
            1_000_000L,
        )
        assertEquals(listOf(1_000_000L, 1_001_000L, 1_005_000L), s.map { it.epochMs })
        assertEquals(-3.7, s[0].latitude!!, 1e-9)
        assertFalse(s[1].hasPosition)
        assertNull(s[1].altitudeM)
        assertEquals(106, s[2].heartRateBpm)
        assertEquals(20.0, s[2].distanceM!!, 1e-9)
        assertNull(s[2].powerW)
        assertNull("a velocidade é calculada pela posição", s[2].speedMps)
        assertEquals(emptyList<ActivitySample>(), StravaParser.samples("{}", 0L))
    }

    @Test
    fun tokensAreRead() {
        val json = """{"token_type":"Bearer","access_token":"a","refresh_token":"r","expires_at":123,"athlete":{"firstname":"Fulano"}}"""
        assertEquals("r", StravaParser.tokens(json).refresh)
        assertEquals("Fulano", StravaParser.athleteName(json))
        assertNull(StravaParser.athleteName("""{"access_token":"a"}"""))
    }

    /** Velocidade pela posição, mesmo com a distância do sensor andando em degraus; um salto do GPS some na mediana. */
    @Test
    fun speedComesFromPosition() {
        val metersPerDeg = 111_195.0
        val s = (0..20).map { i ->
            val jump = if (i == 10) 8.0 else 0.0
            ActivitySample(
                epochMs = i * 4_000L, latitude = (i * 20.0 + jump) / metersPerDeg, longitude = 0.0,
                distanceM = if (i % 2 == 0) i * 20.0 else (i - 1) * 20.0,
            )
        }
        val tl = RideTimeline.from(s)
        for (i in listOf(3, 7, 15)) assertEquals(18f, tl.snapshotAt(i * 4_000L).speedKmh!!, 0.3f)
        assertEquals(18f, tl.snapshotAt(10 * 4_000L).speedKmh!!, 8f)
    }
}
