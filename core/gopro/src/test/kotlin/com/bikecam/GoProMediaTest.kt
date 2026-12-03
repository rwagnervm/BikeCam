package com.bikecam

import com.bikecam.gopro.GoProFile
import com.bikecam.gopro.GoProHttp
import com.bikecam.gopro.GoProMedia
import com.bikecam.gopro.PhoneVideo
import com.bikecam.gopro.PhoneVideoMatch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class GoProMediaTest {
    private val json = """{"id":"1554375628411872255","media":[{"d":"100GOPRO","fs":[
        {"n":"GX010127.MP4","cre":"1696600109","mod":"1696600109","glrv":"817767","ls":"-1","s":"4001051481"},
        {"n":"GOPR0001.JPG","cre":"1696600100","mod":"1696600100","s":"2100000"},
        {"n":"G0010007.JPG","g":"1","b":"7","l":"36","cre":"1696600200","mod":"1696600200","s":"170856763","t":"b","m":[]},
        {"n":"GX010128.MP4","cre":"1696700000","mod":"1696700000","glrv":"1","ls":"-1","s":"5000"},
        {"n":"GX020127.MP4","cre":"1696600109","mod":"1696600109","glrv":"1","ls":"-1","s":"77"},
        {"n":"../evil.MP4","cre":"1","mod":"1","s":"1"}]},
        {"d":"101GOPRO","fs":[{"n":"GX010127.MP4","cre":"1696800000","mod":"1696800000","s":"9"}]}]}"""

    @Test
    fun listKeepsOnlyVideosAndGroupsChapters() {
        val files = GoProMedia.parseList(json)
        assertEquals(4, files.size)
        assertEquals(4001051481L, files[0].size) // passa de 32 bits
        val recs = GoProMedia.recordings(files)
        assertEquals(listOf("101GOPRO/GX010127.MP4", "100GOPRO/GX010128.MP4", "100GOPRO/GX010127.MP4"), recs.map { it.key })
        assertEquals(listOf("GX010127.MP4", "GX020127.MP4"), recs[2].files.map { it.name })
        assertEquals(emptyList<GoProFile>(), GoProMedia.parseList("""{"id":"1"}"""))
    }

    @Test
    fun info() {
        val i = GoProMedia.parseInfo("""{"ct":"0","cre":"1","s":"2","dur":"78","w":"3840","h":"2160","fps":"60000","fps_denom":"1001"}""")
        assertEquals(78, i.durationSec)
        assertEquals(3840, i.width)
        assertEquals(59.94f, i.fps!!, 0.01f)
        assertEquals(0, i.rotation)
        // Câmera deitada: largura e altura de quem assiste.
        val p = GoProMedia.parseInfo("""{"dur":"7","w":"3840","h":"2160","rot":"270","fps":"30000","fps_denom":"1001"}""")
        assertEquals(listOf(270, 2160, 3840), listOf(p.rotation, p.width, p.height))
    }

    private fun v(name: String, size: Long, epochMs: Long, uri: String = name) = PhoneVideo(uri, name, size, epochMs, 1000, 3840, 2160)

    @Test
    fun phoneVideosGroupChaptersAndDropCopies() {
        val h = 3_600_000L
        val day = 24 * h
        val recs = PhoneVideoMatch.group(
            listOf(
                v("GX020140_1796052701999.MP4", 20, 10 * day),
                v("GX010140_1796052701463.MP4", 10, 10 * day),
                v("GX010140.MP4", 10, 10 * day, "copia"), // o mesmo capítulo, exportado duas vezes
                v("GX010140_1799999999999.MP4", 99, 90 * day), // número reusado meses depois
                v("GX010146_1796052766563.MP4", 30, 11 * day),
            ),
        )
        assertEquals(listOf(1, 1, 2), recs.map { it.parts.size })
        assertEquals(listOf(10L, 20L), recs[2].parts.map { it.size })
    }

    @Test
    fun cameraRecordingIsMatchedByChapterAndSize() {
        val rec = GoProMedia.recordings(listOf(GoProFile("100GOPRO", "GX010140.MP4", 10, 1), GoProFile("100GOPRO", "GX020140.MP4", 20, 1)))[0]
        val one = v("GX010140_1796052701463.MP4", 10, 0)
        val two = v("GX020140_1796052701999.MP4", 20, 0)
        assertEquals(listOf(one, two), PhoneVideoMatch.match(rec, PhoneVideoMatch.group(listOf(two, one))))
        assertNull(PhoneVideoMatch.match(rec, PhoneVideoMatch.group(listOf(one))))
        assertNull(PhoneVideoMatch.match(rec, PhoneVideoMatch.group(listOf(one, two.copy(size = 21)))))
    }

    @Test
    fun cameraClockOffsetComesFromAVideoInBothPlaces() {
        val camera = GoProMedia.recordings(listOf(GoProFile("100GOPRO", "GX010140.MP4", 10, 1_795_894_560L - 3 * 3600)))
        val phone = PhoneVideoMatch.group(listOf(v("GX010140_1796052701463.MP4", 10, 1_795_894_561_000L)))
        assertEquals(3 * 3_600_000L, PhoneVideoMatch.cameraOffsetMs(camera, phone))
        assertNull(PhoneVideoMatch.cameraOffsetMs(camera, emptyList()))
    }
}

class GoProHttpTest {
    @get:Rule val tmp = TemporaryFolder()
    private val data = ByteArray(1_500_000) { (it * 31 % 251).toByte() }
    private val file = GoProFile("100GOPRO", "GX010001.MP4", data.size.toLong(), 1234)
    private lateinit var server: ServerSocket
    private lateinit var http: GoProHttp
    private val ranges = java.util.Collections.synchronizedList(ArrayList<String?>())
    private var honorRange = true
    private var truncateAt: Int? = null

    @Before
    fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use { serve(it) } } }
            }
        }
        http = client()
    }

    @After fun stop() = server.close()

    private fun client() = GoProHttp({ it.openConnection() }, "http://127.0.0.1:${server.localPort}")

    private fun serve(socket: Socket) {
        val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
        val out = socket.getOutputStream()
        fun head(status: String, length: Int) = out.write("HTTP/1.1 $status\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
        if (!lines[0].startsWith("GET /videos/DCIM/100GOPRO/GX010001.MP4 ")) {
            head("503 Busy", 0)
            return
        }
        val range = lines.firstOrNull { it.startsWith("Range:", ignoreCase = true) }?.substringAfter(':')?.trim()
        ranges += range
        val from = if (honorRange && range != null) range.removePrefix("bytes=").removeSuffix("-").toInt() else 0
        val to = truncateAt ?: data.size
        head(if (from > 0) "206 Partial Content" else "200 OK", to - from)
        out.write(data, from, to - from)
        out.flush()
    }

    @Test
    fun downloads() {
        val target = tmp.root.resolve("100GOPRO/GX010001.MP4")
        var last = 0L
        http.download(file, target) { last = it }
        assertArrayEquals(data, target.readBytes())
        assertEquals(file.size, last)
        assertFalse(GoProHttp.partFile(target, file).exists())
    }

    @Test
    fun resumesFromThePartialFile() {
        val target = tmp.root.resolve("GX010001.MP4")
        truncateAt = 600_000
        assertThrows(IOException::class.java) { http.download(file, target) {} }
        assertFalse(target.exists())
        assertEquals(600_000L, GoProHttp.partFile(target, file).length())
        truncateAt = null
        http.download(file, target) {}
        assertArrayEquals(data, target.readBytes())
        assertEquals(listOf(null, "bytes=600000-"), ranges)
    }

    @Test
    fun restartsIfTheCameraIgnoresTheRange() {
        val target = tmp.root.resolve("GX010001.MP4")
        GoProHttp.partFile(target, file).writeBytes(ByteArray(1000))
        honorRange = false
        http.download(file, target) {}
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun abortKeepsThePartialFileForLater() {
        val target = tmp.root.resolve("GX010001.MP4")
        assertThrows(IOException::class.java) { http.download(file, target) { if (it > 300_000) http.abort() } }
        val part = GoProHttp.partFile(target, file)
        assertTrue(part.length() in 300_001 until file.size)
        client().download(file, target) {}
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun busyCameraGivesAReadableError() {
        val e = assertThrows(IOException::class.java) { http.list() }
        assertTrue(e.message!!.contains("ocupada"))
    }
}
