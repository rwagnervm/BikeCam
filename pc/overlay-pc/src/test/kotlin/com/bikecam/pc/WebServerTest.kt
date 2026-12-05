package com.bikecam.pc

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class WebServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = Fixtures.FakeStrava()
    private val http = HttpClient.newHttpClient()
    private lateinit var videos: File
    private lateinit var outDir: File
    private lateinit var server: WebServer
    private lateinit var base: String

    @Before
    fun setUp() {
        videos = tmp.newFolder("videos")
        outDir = tmp.newFolder("saida")
        val data = tmp.newFolder("dados")
        val strava = PcStrava(data, null to null, fake.server.url)
        server = WebServer(Workspace(videos, outDir, data, null), strava, "127.0.0.1", 0, listOf(" Servidor "))
        server.start()
        base = "http://127.0.0.1:${server.port}"
        // Sem mapa: os testes não acessam a internet.
        post("/api/layout", JSONObject().put("map", "NONE"))
    }

    @After
    fun tearDown() {
        server.stop()
        fake.close()
    }

    private fun send(req: HttpRequest.Builder, path: String): HttpResponse<ByteArray> =
        http.send(req.uri(URI(base + path)).build(), HttpResponse.BodyHandlers.ofByteArray())

    private fun get(path: String, vararg headers: String): HttpResponse<ByteArray> {
        val b = HttpRequest.newBuilder().GET()
        if (headers.isNotEmpty()) b.headers(*headers)
        return send(b, path)
    }

    private fun postRaw(path: String, body: ByteArray, header: Boolean = true): HttpResponse<ByteArray> {
        val b = HttpRequest.newBuilder().POST(HttpRequest.BodyPublishers.ofByteArray(body))
        if (header) b.header("X-BikeCam", "1")
        return send(b, path)
    }

    private fun post(path: String, body: JSONObject = JSONObject(), expect: Int = 200): JSONObject {
        val r = postRaw(path, body.toString().toByteArray())
        assertEquals("$path: ${r.text()}", expect, r.statusCode())
        return JSONObject(r.text())
    }

    private fun HttpResponse<ByteArray>.text() = body().toString(Charsets.UTF_8)

    private fun state() = JSONObject(get("/api/state").text())

    private fun waitFor(what: String, condition: (JSONObject) -> Boolean): JSONObject {
        val limit = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < limit) {
            val s = state()
            if (condition(s)) return s
            Thread.sleep(100)
        }
        error("não aconteceu: $what")
    }

    @Test
    fun pageAndProtections() {
        assertEquals(200, get("/").statusCode())
        assertEquals(404, get("/nada").statusCode())
        assertEquals(403, postRaw("/api/video", ByteArray(0), header = false).statusCode())
        // Nome não autorizado no Host (DNS rebinding): o HttpClient não deixa mudar o Host, então vai pelo socket.
        java.net.Socket("127.0.0.1", server.port).use { s ->
            val request = listOf("GET /api/state HTTP/1.1", "Host: mal.example", "Connection: close", "", "")
            s.getOutputStream().write(request.joinToString("\r\n").toByteArray())
            assertTrue(s.getInputStream().bufferedReader().readLine().contains("403"))
        }
        post("/api/video", expect = 500)
        post("/api/video", JSONObject().put("chapters", JSONArray(listOf("../x"))), expect = 400)
        post("/api/layout", JSONObject().put("preset", "NADA"), expect = 400)
        post("/api/render", expect = 400)
        assertEquals(404, get("/api/preview/video").statusCode())
        assertEquals(500, get("/api/preview").statusCode())
        post("/api/render/cancel")
    }

    /** Escolhe o vídeo e a trilha pela página, depois de a detecção dos codificadores terminar. */
    private fun chooseVideoAndTrack() {
        Fixtures.video(File(videos, "GX010001.MP4"))
        Fixtures.gpx(File(videos, "pedal.gpx"))
        waitFor("detecção dos codificadores") { !it.isNull("encoders") }
        post("/api/video", JSONObject().put("chapters", JSONArray(listOf("GX010001.MP4"))))
        post("/api/track", JSONObject().put("path", "pedal.gpx"))
    }

    @Test
    fun chooseFilesAndSync() {
        Fixtures.video(File(videos, "GX010001.MP4"))
        Fixtures.gpx(File(videos, "pedal.gpx"))
        val files = JSONObject(get("/api/files").text())
        assertEquals("pedal.gpx", files.getJSONArray("tracks").getString(0))
        waitFor("detecção dos codificadores") { !it.isNull("encoders") }

        post("/api/render", expect = 400) // sem vídeo
        var s = post("/api/video", JSONObject().put("chapters", JSONArray(listOf("GX010001.MP4"))))
        assertEquals(320, s.getJSONObject("recording").getInt("width"))
        post("/api/render", expect = 400) // sem trilha
        s = post("/api/track", JSONObject().put("path", "pedal.gpx"))
        assertEquals("pedal.gpx", s.getJSONObject("track").getString("name"))
        assertTrue(s.has("coverage"))
        val upload = postRaw("/api/track/upload?name=enviada.gpx", File(videos, "pedal.gpx").readBytes())
        assertEquals(upload.text(), 200, upload.statusCode())

        post("/api/sync", JSONObject().put("candidate", 0).put("adjustMs", 500))
        val unknown = post("/api/sync/clock", JSONObject().put("text", "xx").put("positionMs", 0))
        assertTrue(unknown.getString("message").contains("não entendida"))
        val adjusted = post("/api/sync/clock", JSONObject().put("text", "12:00:00").put("positionMs", 0))
        assertTrue(adjusted.getString("message").contains("Ajustado"))
        assertTrue(post("/api/sync/gyro").getString("message").contains("giroscópio"))
        post("/api/sync", JSONObject().put("adjustMs", 0))
    }

    @Test
    fun editLayoutAndPlayPreview() {
        chooseVideoAndTrack()
        val s = post("/api/layout", JSONObject().put("preset", "GAUGES").put("theme", "AMBER").put("map", "NONE"))
        val layout = s.getJSONObject("layout")
        assertEquals("AMBER", layout.getString("theme"))
        val export = get("/api/layout/export")
        assertTrue(export.text().contains("bikecam_layout"))
        post("/api/layout/import", JSONObject().put("json", export.text()))
        val widgets = JSONObject().put("widgets", layout.getJSONArray("widgets"))
        assertTrue(post("/api/layout/edit", widgets).getJSONObject("layout").getBoolean("custom"))
        val request = JSONObject().put("pos", 500).put("w", 320).put("h", 180).put("layout", widgets)
        val hud = postRaw("/api/hud", request.toString().toByteArray())
        assertEquals(200, hud.statusCode())
        assertTrue(hud.headers().firstValue("X-Hud-Bounds").isPresent)
        assertEquals(200, postRaw("/api/hud", ByteArray(0)).statusCode())
        post("/api/layout/reset")
        assertEquals("image/jpeg", get("/api/preview?pos=500&w=320").headers().firstValue("Content-Type").get())

        waitFor("prévia") { it.optJSONObject("previewVideo")?.optBoolean("ready") == true }
        val whole = get("/api/preview/video")
        assertEquals(200, whole.statusCode())
        val len = whole.body().size
        val part = get("/api/preview/video", "Range", "bytes=0-9")
        assertEquals(206, part.statusCode())
        assertEquals(10, part.body().size)
        assertEquals(5, get("/api/preview/video", "Range", "bytes=-5").body().size)
        assertEquals(len - 10, get("/api/preview/video", "Range", "bytes=10-").body().size)
        assertEquals(416, get("/api/preview/video", "Range", "bytes=$len-").statusCode())
    }

    @Test
    fun renderDownloadAndCancel() {
        chooseVideoAndTrack()
        post("/api/render", JSONObject().put("fromMs", 2_000).put("toMs", 2_000), expect = 400)
        val encoders = state().getJSONArray("encoders")
        val cpu = (0 until encoders.length()).map { encoders.getJSONObject(it) }.last { it.getString("codec") == "H264" }.getInt("id")
        post("/api/render", JSONObject().put("encoder", cpu).put("res", "ORIGINAL").put("hudFps", 5))
        val done = waitFor("renderização") { it.getJSONObject("render").getBoolean("finished") }.getJSONObject("render")
        assertTrue(done.toString(), done.has("url"))
        val video = get(done.getString("url"))
        assertEquals(200, video.statusCode())
        assertTrue(video.body().isNotEmpty())
        assertEquals(404, get("/saida/..%2Fvideos%2Fpedal.gpx").statusCode())
        assertEquals(404, get("/saida/nada.mp4").statusCode())

        // Outra, cancelada no meio (em 1080p demora o bastante).
        post("/api/render", JSONObject().put("encoder", cpu).put("res", "P1080").put("hudFps", 60))
        post("/api/render", expect = 400)
        post("/api/render/cancel")
        val cancelled = waitFor("cancelamento") { it.getJSONObject("render").getBoolean("finished") }.getJSONObject("render")
        assertEquals("Cancelada", cancelled.optString("error"))
    }

    @Test
    fun stravaThroughThePage() {
        assertEquals("sem o app configurado", 400, get("/strava/login").statusCode())
        post("/api/strava/app", JSONObject().put("clientId", "x"), expect = 400)
        val app = JSONObject().put("clientId", "123").put("clientSecret", Fixtures.SECRET)
        assertTrue(post("/api/strava/app", app).getJSONObject("strava").getBoolean("configured"))
        val login = get("/strava/login")
        assertEquals(302, login.statusCode())
        val loginState = login.headers().firstValue("Location").get().substringAfter("state=").substringBefore('&')
        val refused = get("/strava/callback?state=errado")
        assertTrue(refused.headers().firstValue("Location").get().startsWith("/?strava=Resposta"))
        val again = get("/strava/login").headers().firstValue("Location").get().substringAfter("state=").substringBefore('&')
        assertTrue(again != loginState)
        val ok = get("/strava/callback?state=$again&code=c&scope=read,activity%3Aread_all")
        assertEquals("/?strava=ok", ok.headers().firstValue("Location").get())

        val list = JSONObject(get("/api/strava/activities?page=1").text())
        assertEquals("Pedal", list.getJSONArray("activities").getJSONObject(0).getString("name"))
        val s = post("/api/strava/use", JSONObject().put("id", 7))
        assertEquals("Strava", s.getJSONObject("track").getString("format"))

        // Com o vídeo escolhido, a lista vem dos dias dele.
        Fixtures.video(File(videos, "GX010001.MP4"))
        post("/api/video", JSONObject().put("chapters", JSONArray(listOf("GX010001.MP4"))))
        val near = JSONObject(get("/api/strava/activities?near=1").text())
        assertTrue(near.getBoolean("near"))
        assertTrue(near.getJSONArray("activities").getJSONObject(0).getBoolean("covers"))

        fake.apiError = 429
        assertEquals(502, get("/api/strava/activities").statusCode())
        post("/api/strava/disconnect")
        assertTrue(post("/api/strava/forget").getJSONObject("strava").getBoolean("configured").not())
    }
}
