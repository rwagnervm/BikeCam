package com.bikecam.pc

import com.sun.net.httpserver.HttpServer
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.InetSocketAddress
import java.time.Instant

/** Vídeos, trilhas e servidores falsos para os testes: nada aqui acessa a internet. */
object Fixtures {
    /** Início do vídeo e da trilha de teste. */
    val T0: Instant = Instant.parse("2026-11-21T12:00:00Z")

    /** Vídeo curto gerado pelo FFmpeg; sem FFmpeg, o teste é pulado (o CI instala). */
    fun video(file: File, seconds: Int = 2, size: String = "320x180", audio: Boolean = true, created: Instant? = T0): File {
        assumeTrue("FFmpeg não instalado", Ffmpeg.version() != null)
        file.parentFile.mkdirs()
        val cmd = buildList {
            addAll(listOf(Ffmpeg.ffmpeg, "-hide_banner", "-v", "error", "-nostdin", "-y"))
            addAll(listOf("-f", "lavfi", "-i", "testsrc2=s=$size:r=10"))
            if (audio) addAll(listOf("-f", "lavfi", "-i", "sine=frequency=440"))
            addAll(listOf("-t", seconds.toString(), "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p"))
            if (audio) addAll(listOf("-c:a", "aac"))
            created?.let { addAll(listOf("-metadata", "creation_time=$it")) }
            add(file.path)
        }
        val p = ProcessBuilder(cmd).inheritIO().start()
        check(p.waitFor() == 0) { "FFmpeg não gerou o vídeo de teste" }
        return file
    }

    /** Trilha GPX de [seconds] pontos, um por segundo, começando em [start]. */
    fun gpx(file: File, start: Instant = T0, seconds: Int = 600): File {
        file.parentFile.mkdirs()
        val points = (0 until seconds).joinToString("") { i ->
            val lat = -15.79 + 0.01 * kotlin.math.sin(i / 100.0)
            val lon = -47.88 + 0.01 * kotlin.math.cos(i / 100.0)
            """<trkpt lat="$lat" lon="$lon"><ele>${1000 + i % 50}</ele><time>${start.plusSeconds(i.toLong())}</time></trkpt>"""
        }
        file.writeText("""<?xml version="1.0"?><gpx version="1.1"><trk><trkseg>$points</trkseg></trk></gpx>""")
        return file
    }

    /** PNG liso, no formato de um tile de mapa. */
    fun tilePng(size: Int = 256): ByteArray {
        val s = Surface.makeRasterN32Premul(size, size)
        s.canvas.clear(0xFF88AA88.toInt())
        return s.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    class Reply(val code: Int = 200, val body: ByteArray = ByteArray(0)) {
        constructor(code: Int, text: String) : this(code, text.toByteArray())
    }

    /** Servidor HTTP local; [handler] recebe "MÉTODO /caminho?consulta" e o corpo. */
    class FakeServer(handler: (request: String, body: String) -> Reply) : AutoCloseable {
        val requests: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url: String

        init {
            server.createContext("/") { ex ->
                val line = "${ex.requestMethod} ${ex.requestURI}"
                requests.add(line)
                val reply = handler(line, ex.requestBody.readBytes().toString(Charsets.UTF_8))
                ex.sendResponseHeaders(reply.code, if (reply.body.isEmpty()) -1L else reply.body.size.toLong())
                if (reply.body.isNotEmpty()) ex.responseBody.write(reply.body)
                ex.close()
            }
            server.start()
            url = "http://127.0.0.1:${server.address.port}"
        }

        override fun close() = server.stop(0)
    }

    /** Strava de mentira, com uma atividade que cobre [T0]. */
    class FakeStrava : AutoCloseable {
        /** Código HTTP forçado para a próxima chamada de token ou de API (0 = normal). */
        @Volatile var tokenError = 0

        @Volatile var apiError = 0

        @Volatile var expiresIn = 3_600L

        @Volatile var emptyStreams = false

        val server = FakeServer { request, _ ->
            val now = System.currentTimeMillis() / 1000
            when {
                "/oauth/token" in request ->
                    if (tokenError != 0) {
                        Reply(tokenError, "{}")
                    } else {
                        Reply(
                            200,
                            """{"access_token":"a","refresh_token":"r","expires_at":${now + expiresIn},"athlete":{"firstname":"Ana"}}""",
                        )
                    }
                "/oauth/deauthorize" in request -> Reply(200, "{}")
                apiError != 0 -> Reply(apiError, "{}")
                "/athlete/activities" in request -> Reply(
                    200,
                    """[{"id":7,"name":"Pedal","sport_type":"Ride","start_date":"${T0.minusSeconds(60)}",""" +
                        """"elapsed_time":600,"distance":4200.0,"start_latlng":[-15.79,-47.88]}]""",
                )
                "/activities/7/streams" in request ->
                    if (emptyStreams) {
                        Reply(200, "{}")
                    } else {
                        Reply(200, """{"time":{"data":[0,1,2]},"latlng":{"data":[[-15.79,-47.88],[-15.7901,-47.88],[-15.7902,-47.88]]}}""")
                    }
                else -> Reply(404, "{}")
            }
        }

        override fun close() = server.close()
    }

    const val SECRET = "0123456789abcdef0123456789abcdef01234567"
}
