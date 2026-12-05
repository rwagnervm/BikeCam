package com.bikecam.pc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.URI

class PcStravaFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = Fixtures.FakeStrava()

    private fun strava(site: String = fake.server.url) = PcStrava(tmp.root, "123" to Fixtures.SECRET, site)

    private fun PcStrava.state(): String =
        URI(loginUrl("http://localhost/strava/callback")).rawQuery.split('&').first { it.startsWith("state=") }.substringAfter('=')

    private fun PcStrava.login() = finishLogin(mapOf("state" to state(), "code" to "c", "scope" to "read,activity:read_all"))

    @After fun close() = fake.close()

    @Test
    fun loginListsAndDisconnects() {
        val s = strava()
        s.login()
        assertTrue(s.status().connected)
        assertEquals("Ana", s.status().athlete)

        val list = s.activities(0, 10, 20)
        assertEquals("Pedal", list.single().name)
        assertTrue(fake.server.requests.last(), fake.server.requests.last().contains("page=1&after=10&before=20"))
        assertEquals(3, s.samples(7).second.size)
        assertThrows(IllegalArgumentException::class.java) { s.samples(8) }
        fake.emptyStreams = true
        assertThrows(IOException::class.java) { s.samples(7) }

        s.disconnect()
        assertFalse(s.status().connected)
        assertTrue(fake.server.requests.any { "/oauth/deauthorize" in it })
        assertThrows(IOException::class.java) { s.activities(1, null, null) }
    }

    @Test
    fun loginRefusals() {
        val s = strava()
        assertThrows(IOException::class.java) { s.finishLogin(mapOf("state" to s.state(), "error" to "access_denied")) }
        assertThrows(IOException::class.java) { s.finishLogin(mapOf("state" to s.state())) }
        assertFalse(s.status().connected)
    }

    @Test
    fun refreshesExpiredTokenAndForgetsRevokedAccess() {
        fake.expiresIn = 0
        val s = strava()
        s.login()
        s.activities(1, null, null)
        assertEquals(2, fake.server.requests.count { "/oauth/token" in it })

        // Erro passageiro: mantém a conexão. Acesso revogado: esquece os tokens.
        fake.tokenError = 500
        assertThrows(IOException::class.java) { s.activities(1, null, null) }
        assertTrue(s.status().connected)
        fake.tokenError = 401
        val e = assertThrows(IOException::class.java) { s.activities(1, null, null) }
        assertTrue(e.message!!, e.message!!.contains("revogado"))
        assertFalse(s.status().connected)
    }

    @Test
    fun explainsHttpErrors() {
        val s = strava()
        s.login()
        val expected = mapOf(400 to "recusou", 403 to "negou", 404 to "não encontrada", 429 to "Limite", 500 to "Erro do Strava")
        for ((code, text) in expected) {
            fake.apiError = code
            val e = assertThrows(IOException::class.java) { s.activities(1, null, null) }
            assertTrue(e.message!!, e.message!!.contains(text))
        }
    }

    @Test
    fun noConnection() {
        val s = strava("http://127.0.0.1:1")
        val e = assertThrows(IOException::class.java) { s.login() }
        assertTrue(e.message!!, e.message!!.contains("Sem conexão"))
    }

    @Test
    fun anotherAppDropsTheTokens() {
        val s = strava()
        s.saveApp("123", Fixtures.SECRET)
        s.login()
        s.saveApp("999", Fixtures.SECRET)
        assertFalse(s.status().connected)
    }
}
