package com.bikecam.pc

import com.bikecam.hud.MapBackground
import com.bikecam.hud.MapLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcTilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun provider(base: String) =
        PcTileProvider("falso", "© teste", MapLook.NATURAL, ".png", 512) { z, x, y -> "$base/$z/$x/$y.png" }

    @Test
    fun providers() {
        assertNull(PcTileProvider.of(MapBackground.NONE, "k"))
        assertEquals(PcTileProvider.OSM, PcTileProvider.of(MapBackground.STREETS, null))
        assertNull(PcTileProvider.of(MapBackground.SATELLITE, " "))
        assertTrue(PcTileProvider.of(MapBackground.SATELLITE, "chave")!!.url(1, 2, 3).endsWith("/1/2/3.jpg?key=chave"))
        assertTrue(PcTileProvider.OSM.url(1, 2, 3).endsWith("/1/2/3.png"))
    }

    @Test
    fun downloadsOnceAndReusesTheDisk() {
        Fixtures.FakeServer { _, _ -> Fixtures.Reply(200, Fixtures.tilePng()) }.use { server ->
            val cache = PcTileCache(tmp.root, provider(server.url))
            assertEquals("© teste", cache.attribution)
            assertEquals(MapLook.NATURAL, cache.look)
            assertEquals(512, cache.tileSizePx)
            assertNull(cache.peek(3, 1, 1))
            assertNotNull(cache.await(3, 1, 1, 5_000))
            assertNotNull(cache.peek(3, 1, 1))
            assertNotNull(cache.tile(3, 1, 1))
            assertEquals("o tamanho vem do tile baixado", 256, cache.tileSizePx)
            // x dá a volta no mundo; y não.
            assertNotNull(cache.await(3, 9, 1, 5_000))
            assertNull(cache.tile(3, 1, 8))
            assertNull(cache.await(3, 1, -1, 10))
            assertNull(cache.peek(3, 1, 8))
            assertEquals(1, server.requests.size)

            // Outro programa: lê do disco sem pedir de novo.
            assertNotNull(PcTileCache(tmp.root, provider(server.url)).await(3, 1, 1, 5_000))
            assertEquals(1, server.requests.size)

            // tile() não espera: pede em segundo plano.
            assertNull(cache.tile(4, 2, 2))
            assertNotNull(cache.await(4, 2, 2, 5_000))
        }
    }

    @Test
    fun failuresAreNotRetriedAtOnce() {
        Fixtures.FakeServer { request, _ ->
            if ("/2/0/0" in request) Fixtures.Reply(200, "isto não é uma imagem") else Fixtures.Reply(500, "")
        }.use { server ->
            val cache = PcTileCache(tmp.root, provider(server.url))
            assertNull(cache.await(2, 1, 1, 5_000))
            assertNull(cache.await(2, 1, 1, 5_000))
            assertNull(cache.await(2, 0, 0, 5_000))
            assertEquals(2, server.requests.size)
        }
        // Sem servidor (sem internet): o erro de rede não passa daqui.
        assertNull(PcTileCache(tmp.root, provider("http://127.0.0.1:1")).await(2, 1, 1, 5_000))
    }
}
