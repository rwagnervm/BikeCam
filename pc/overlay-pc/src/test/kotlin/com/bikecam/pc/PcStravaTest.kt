package com.bikecam.pc

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.URI
import java.nio.file.Files

class PcStravaTest {
    @get:Rule val tmp = TemporaryFolder()

    private val secret = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun appFromEnvOrPage() {
        val none = PcStrava(tmp.root, null to null)
        assertFalse(none.status().configured)
        assertThrows(IllegalArgumentException::class.java) { none.loginUrl("http://localhost:8080/strava/callback") }

        val env = PcStrava(tmp.root, "111" to secret)
        assertTrue(env.status().configured)
        assertFalse(env.status().ownApp)
        // O digitado na página vale no lugar do das variáveis.
        env.saveApp(" 222 ", secret)
        assertTrue(env.status().ownApp)
        assertTrue(env.loginUrl("http://localhost:8080/strava/callback").contains("client_id=222&"))
    }

    @Test
    fun rejectsTypos() {
        val s = PcStrava(tmp.root, null to null)
        assertThrows(IllegalArgumentException::class.java) { s.saveApp("abc", secret) }
        assertThrows(IllegalArgumentException::class.java) { s.saveApp("123", "curto") }
        assertFalse(s.status().configured)
    }

    @Test
    fun savedOnlyForTheOwner() {
        PcStrava(tmp.root, null to null).saveApp("333", secret)
        val f = tmp.root.resolve("strava.json")
        assertEquals("333", JSONObject(f.readText()).getString("clientId"))
        runCatching { Files.getPosixFilePermissions(f.toPath()) }.getOrNull()?.let {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(it))
        }
        // Outra instância (programa reiniciado) lê o mesmo arquivo; esquecer apaga.
        val again = PcStrava(tmp.root, null to null)
        assertTrue(again.status().ownApp)
        again.forgetApp()
        assertFalse(f.exists())
    }

    @Test
    fun loginUrlAndState() {
        val s = PcStrava(tmp.root, "444" to secret)
        val url = URI(s.loginUrl("http://localhost:8080/strava/callback"))
        assertEquals("www.strava.com", url.host)
        val q = url.rawQuery.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        assertEquals("http://localhost:8080/strava/callback", q["redirect_uri"])
        assertEquals("read,activity:read_all", q["scope"])
        // Volta com outro "state" (pedido forjado): recusa sem chamar o Strava.
        val e = assertThrows(IOException::class.java) { s.finishLogin(mapOf("state" to "outro", "code" to "x", "scope" to "activity:read_all")) }
        assertTrue(e.message!!.contains("inesperada"))
        // O state vale uma vez só.
        assertThrows(IOException::class.java) { s.finishLogin(mapOf("state" to q.getValue("state"), "code" to "x", "scope" to "activity:read_all")) }
        assertFalse(s.status().connected)
    }

    @Test
    fun deniedScope() {
        val s = PcStrava(tmp.root, "555" to secret)
        val state = URI(s.loginUrl("http://localhost/strava/callback")).rawQuery.split('&').first { it.startsWith("state=") }.substringAfter('=')
        val e = assertThrows(IOException::class.java) { s.finishLogin(mapOf("state" to state, "code" to "x", "scope" to "read")) }
        assertTrue(e.message!!.contains("ver atividades"))
    }
}
