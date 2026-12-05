package com.bikecam.pc

import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudPreset
import com.bikecam.hud.HudWidget
import com.bikecam.hud.WidgetPlacement
import com.bikecam.settings.MountOrientation
import com.bikecam.hud.HudTheme
import com.bikecam.hud.MapBackground
import com.bikecam.render.OutputCodec
import com.bikecam.render.OutputResolution
import com.bikecam.render.SyncMath
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** Estado da renderização em andamento (ou da última), para a página acompanhar. */
class RenderTask(val out: File, val durationMs: Long) {
    val control = RenderControl()
    val startedAt = System.currentTimeMillis()

    @Volatile var result: RenderResult? = null
    @Volatile var error: String? = null
    @Volatile var finished = false
}

/**
 * Página local do BikeCam Overlay PC: escolher vídeo e trilha, sincronizar com a prévia, escolher o
 * layout e acompanhar a renderização. Só a API JSON e uma página estática; o servidor HTTP é o do
 * próprio Java (sem dependências).
 */
class WebServer(private val ws: Workspace, private val strava: PcStrava, host: String, port: Int, extraHosts: Collection<String> = emptyList()) {
    private val server = HttpServer.create(InetSocketAddress(host, port), 0)

    /**
     * Nomes aceitos no cabeçalho Host. Sem senha na página, isto impede que um site qualquer, apontando
     * um domínio próprio para 127.0.0.1 (DNS rebinding), leia a página e os passeios do Strava.
     */
    private val allowedHosts: Set<String> = (setOf("localhost", "127.0.0.1", "[::1]") + extraHosts.map { it.trim().lowercase() } +
        listOf(host.lowercase()).filter { it != "0.0.0.0" && it != "::" }).filter { it.isNotEmpty() }.toSet()

    @Volatile private var encoders: List<Encoder>? = null
    private val previewVideo = PreviewVideo(File(ws.dataDir, "previas"))
    @Volatile private var ffmpegVersion: String? = null
    @Volatile private var task: RenderTask? = null
    private val renderThread = Executors.newSingleThreadExecutor { r -> Thread(r, "overlay-pc-render").apply { isDaemon = true } }
    private val fmt = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ws.zone)

    /** Porta em uso (útil quando se pede a 0). */
    val port: Int get() = server.address.port

    fun stop() {
        task?.control?.cancel()
        server.stop(0)
        (server.executor as? java.util.concurrent.ExecutorService)?.shutdown()
        renderThread.shutdown()
    }

    fun start() {
        // A detecção codifica alguns quadros com cada acelerador: leva alguns segundos.
        Thread {
            ffmpegVersion = Ffmpeg.version()
            encoders = OutputCodec.entries.flatMap { Ffmpeg.detect(it) }
            // Vídeo escolhido antes de a detecção terminar: a cópia da prévia espera para usar a GPU.
            synchronized(ws) { ws.recording }?.let { previewVideo.prepare(it, encoders) }
        }.apply { isDaemon = true }.start()
        server.executor = Executors.newFixedThreadPool(4)
        server.createContext("/") { ex -> handle(ex) }
        server.start()
    }

    private fun handle(ex: HttpExchange) {
        try {
            val path = ex.requestURI.path
            val method = ex.requestMethod
            val hostName = (ex.requestHeaders.getFirst("Host") ?: "").lowercase().replace(Regex(":\\d+$"), "")
            if (hostName !in allowedHosts) {
                send(ex, 403, "text/plain; charset=utf-8", "Endereço \"$hostName\" não autorizado; inclua-o em OVERLAY_HOSTS.".toByteArray())
                return
            }
            // Pedidos que mudam algo vêm só da própria página (outro site não consegue mandar este cabeçalho).
            if (method == "POST" && ex.requestHeaders.getFirst("X-BikeCam") != "1") {
                json(ex, JSONObject().put("error", "pedido sem o cabeçalho da página"), 403)
                return
            }
            when {
                method == "GET" && (path == "/" || path == "/index.html") -> static(ex, "/web/index.html", "text/html; charset=utf-8")
                method == "GET" && path == "/api/state" -> json(ex, state())
                method == "GET" && path == "/api/files" -> json(ex, files())
                method == "POST" && path == "/api/video" -> {
                    val chapters = body(ex).getJSONArray("chapters").map { it as String }
                    ws.chooseRecording(chapters)
                    encoders?.let { list -> synchronized(ws) { ws.recording }?.let { previewVideo.prepare(it, list) } }
                    json(ex, state())
                }
                method == "POST" && path == "/api/track" -> {
                    ws.chooseTrack(body(ex).getString("path"))
                    json(ex, state())
                }
                method == "POST" && path == "/api/track/upload" -> {
                    val name = query(ex)["name"] ?: "trilha"
                    val bytes = ex.requestBody.readNBytes(MAX_TRACK_BYTES + 1)
                    require(bytes.size <= MAX_TRACK_BYTES) { "Trilha grande demais" }
                    ws.uploadTrack(name, bytes)
                    json(ex, state())
                }
                method == "POST" && path == "/api/sync" -> {
                    val b = body(ex)
                    ws.setSync(b.optInt("candidate", ws.candidateIndex), b.optLong("adjustMs", ws.adjustMs))
                    json(ex, state())
                }
                method == "POST" && path == "/api/sync/clock" -> {
                    val b = body(ex)
                    val ok = ws.syncByClock(b.getString("text"), b.getLong("positionMs"))
                    json(ex, state().put("message", if (ok) "Ajustado pelo relógio do quadro." else "Hora não entendida: use 17:16:41."))
                }
                method == "POST" && path == "/api/sync/gyro" -> {
                    val msg = ws.syncByGyro()
                    json(ex, state().put("message", msg))
                }
                method == "POST" && path == "/api/layout" -> {
                    val b = body(ex)
                    ws.setLayout(
                        HudPreset.valueOf(b.optString("preset", ws.preset.name)),
                        b.optString("theme", "").takeIf { it.isNotEmpty() }?.let(HudTheme::valueOf),
                        MapBackground.valueOf(b.optString("map", ws.mapBackground.name)),
                    )
                    json(ex, state())
                }
                method == "POST" && path == "/api/layout/import" -> {
                    ws.importLayout(body(ex).getString("json"))
                    json(ex, state())
                }
                method == "POST" && path == "/api/layout/edit" -> {
                    ws.editLayout(parseLayout(body(ex)))
                    json(ex, state())
                }
                method == "POST" && path == "/api/layout/reset" -> {
                    ws.editLayout(null)
                    json(ex, state())
                }
                method == "GET" && path == "/api/layout/export" -> {
                    val (layout, orientation) = synchronized(ws) { ws.layout() to (ws.recording?.orientation ?: MountOrientation.LANDSCAPE) }
                    ex.responseHeaders.add("Content-Disposition", "attachment; filename=\"bikecam-layout.json\"")
                    send(ex, 200, "application/json; charset=utf-8", layout.toJson(orientation).toByteArray())
                }
                method == "POST" && path == "/api/hud" -> {
                    val b = body(ex)
                    val (png, bounds) = ws.hudImage(
                        b.optLong("pos"), b.optInt("w", 1280), b.optInt("h", 720),
                        b.optJSONObject("layout")?.let(::parseLayout), b.optBoolean("live"),
                    )
                    val rects = JSONObject()
                    bounds.forEach { (w, r) -> rects.put(w.name, JSONArray(listOf(r.left, r.top, r.right, r.bottom).map { Math.round(it * 10) / 10.0 })) }
                    ex.responseHeaders.add("X-Hud-Bounds", rects.toString())
                    send(ex, 200, "image/png", png)
                }
                method == "GET" && path == "/api/preview/video" -> {
                    val r = synchronized(ws) { ws.recording }
                    val f = r?.let { previewVideo.fileFor(it) }
                    if (f == null) send(ex, 404, "text/plain; charset=utf-8", "prévia ainda não está pronta".toByteArray()) else sendFile(ex, f, "video/mp4")
                }
                method == "GET" && path == "/api/preview" -> {
                    val q = query(ex)
                    val jpg = ws.preview(q["pos"]?.toLongOrNull() ?: 0L, q["w"]?.toIntOrNull() ?: 960)
                    send(ex, 200, "image/jpeg", jpg)
                }
                method == "POST" && path == "/api/render" -> json(ex, startRender(body(ex)))
                method == "POST" && path == "/api/render/cancel" -> {
                    task?.control?.cancel()
                    json(ex, state())
                }
                method == "GET" && path == "/strava/login" -> redirect(ex, strava.loginUrl("http://${ex.requestHeaders.getFirst("Host")}/strava/callback"))
                method == "GET" && path == "/strava/callback" -> {
                    val result = try {
                        strava.finishLogin(query(ex))
                        "strava=ok"
                    } catch (e: Exception) {
                        "strava=" + java.net.URLEncoder.encode(e.message ?: e.javaClass.simpleName, Charsets.UTF_8)
                    }
                    redirect(ex, "/?$result")
                }
                method == "POST" && path == "/api/strava/app" -> {
                    val b = body(ex)
                    strava.saveApp(b.optString("clientId"), b.optString("clientSecret"))
                    json(ex, state())
                }
                method == "POST" && path == "/api/strava/forget" -> {
                    strava.forgetApp()
                    json(ex, state())
                }
                method == "POST" && path == "/api/strava/disconnect" -> {
                    strava.disconnect()
                    json(ex, state())
                }
                method == "GET" && path == "/api/strava/activities" -> json(ex, stravaActivities(query(ex)))
                method == "POST" && path == "/api/strava/use" -> {
                    val (a, samples) = strava.samples(body(ex).getLong("id"))
                    ws.useTrack(a.name, "Strava", samples)
                    json(ex, state())
                }
                method == "GET" && path.startsWith("/saida/") -> download(ex, path.removePrefix("/saida/"))
                else -> send(ex, 404, "text/plain; charset=utf-8", "não encontrado".toByteArray())
            }
        } catch (e: java.io.IOException) {
            // Erros do Strava (e de rede) já vêm com mensagem para a página.
            json(ex, JSONObject().put("error", e.message ?: "erro de rede"), 502)
        } catch (e: IllegalArgumentException) {
            json(ex, JSONObject().put("error", e.message ?: "pedido inválido"), 400)
        } catch (e: Exception) {
            System.err.println("erro em ${ex.requestURI.path}: $e")
            json(ex, JSONObject().put("error", e.message ?: e.javaClass.simpleName), 500)
        } finally {
            ex.close()
        }
    }

    // ---------------- Estado ----------------

    private fun files(): JSONObject {
        val l = ws.list()
        return JSONObject()
            .put("recordings", JSONArray(l.recordings.map { JSONArray(it) }))
            .put("tracks", JSONArray(l.tracks))
    }

    private fun state(): JSONObject = synchronized(ws) {
        val o = JSONObject()
        o.put("ffmpeg", ffmpegVersion ?: JSONObject.NULL)
        o.put("encoders", encoders?.let { list -> JSONArray(list.mapIndexed { i, e -> JSONObject().put("id", i).put("label", "${e.codec.label} · ${e.label}").put("codec", e.codec.name) }) } ?: JSONObject.NULL)
        o.put("videosDir", ws.videosDir.path).put("outDir", ws.outDir.path)
        ws.recording?.let { r ->
            o.put("recording", JSONObject()
                .put("name", r.name)
                .put("chapters", JSONArray(r.chapters.map { it.name }))
                .put("width", r.probe.displayWidth).put("height", r.probe.displayHeight)
                .put("fps", r.probe.fps).put("durationMs", r.probe.durationMs)
                .put("codec", r.probe.codec).put("audio", r.probe.hasAudio))
        }
        ws.track?.let { t ->
            o.put("track", JSONObject()
                .put("name", t.name).put("format", t.format)
                .put("start", fmt.format(Instant.ofEpochMilli(t.timeline.startEpochMs)))
                .put("end", fmt.format(Instant.ofEpochMilli(t.timeline.endEpochMs)))
                .put("distanceKm", t.timeline.totalDistanceM / 1000))
        }
        o.put("candidates", JSONArray(ws.candidates.map { c -> JSONObject().put("label", c.description).put("time", fmt.format(Instant.ofEpochMilli(c.epochMs))) }))
        o.put("candidate", ws.candidateIndex).put("adjustMs", ws.adjustMs)
        val start = ws.startEpochMs
        if (start != null) o.put("start", fmtMs(start)).put("startEpochMs", start)
        val r = ws.recording
        val tl = ws.track?.timeline
        if (start != null && r != null && tl != null) {
            o.put("coverage", SyncMath.coverage(start, r.probe.durationMs, tl.startEpochMs, tl.endEpochMs).name)
        }
        o.put("presets", JSONArray(HudPreset.entries.map { JSONObject().put("id", it.name).put("label", it.label) }))
        o.put("themes", JSONArray(HudTheme.entries.map { JSONObject().put("id", it.name).put("label", it.label) }))
        o.put("layout", JSONObject()
            .put("preset", ws.preset.name).put("theme", ws.theme?.name ?: "")
            .put("custom", ws.editedLayout != null).put("map", ws.mapBackground.name)
            .put("widgets", JSONArray(ws.layout().placements.map { p ->
                JSONObject().put("widget", p.widget.name).put("label", p.widget.label).put("enabled", p.enabled)
                    .put("x", p.x.toDouble()).put("y", p.y.toDouble()).put("scale", p.scale.toDouble()).put("style", p.style.name)
                    .put("styles", JSONArray(p.widget.styles.map { st -> JSONObject().put("id", st.name).put("label", st.label) }))
            })))
        o.put("previewVideo", previewVideo.current?.takeIf { it.recording === ws.recording }?.let { j ->
            JSONObject().put("ready", j.done && j.error == null).put("progress", j.progress.toDouble()).put("error", j.error ?: JSONObject.NULL)
        } ?: JSONObject.NULL)
        o.put("satellite", ws.satelliteAvailable)
        o.put("render", renderState())
        val st = strava.status()
        o.put("strava", JSONObject().put("configured", st.configured).put("ownApp", st.ownApp)
            .put("connected", st.connected).put("athlete", st.athlete ?: JSONObject.NULL))
        o
    }

    /** Passeios do Strava; com `near=1`, só os de um dia antes a um dia depois dos palpites do vídeo. */
    private fun stravaActivities(q: Map<String, String>): JSONObject {
        val times = synchronized(ws) { ws.candidates.map { it.epochMs } }
        val near = q["near"] == "1" && times.isNotEmpty()
        val page = q["page"]?.toIntOrNull() ?: 1
        val list = strava.activities(
            page,
            times.minOrNull()?.let { it / 1000 - DAY_SEC }.takeIf { near },
            times.maxOrNull()?.let { it / 1000 + DAY_SEC }.takeIf { near },
        )
        val sorted = list.sortedByDescending { it.coversAny(times) }
        return JSONObject()
            .put("near", near)
            .put("more", list.size >= PcStrava.PAGE_SIZE)
            .put("activities", JSONArray(sorted.map { a ->
                JSONObject().put("id", a.id).put("name", a.name).put("sport", a.sport)
                    .put("start", fmt.format(Instant.ofEpochMilli(a.startEpochMs)))
                    .put("durationMs", a.elapsedMs).put("distanceKm", a.distanceM / 1000)
                    .put("covers", a.coversAny(times))
            }))
    }

    private fun fmtMs(ms: Long) = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss.SSS").withZone(ws.zone).format(Instant.ofEpochMilli(ms))

    private fun renderState(): Any {
        val t = task ?: return JSONObject.NULL
        val o = JSONObject()
            .put("file", t.out.name)
            .put("stage", t.control.stage)
            .put("progress", t.control.progress.toDouble())
            .put("finished", t.finished)
            .put("elapsedMs", System.currentTimeMillis() - t.startedAt)
        t.error?.let { o.put("error", it) }
        t.result?.let { r ->
            o.put("speed", r.speed).put("width", r.width).put("height", r.height)
                .put("sizeMb", r.out.length() / 1_000_000.0).put("url", "/saida/" + r.out.name)
        }
        return o
    }

    // ---------------- Renderização ----------------

    private fun startRender(b: JSONObject): JSONObject {
        require(task?.finished != false) { "Já há uma renderização em andamento" }
        val list = encoders ?: throw IllegalArgumentException("Ainda detectando a GPU; tente em alguns segundos")
        val job = synchronized(ws) {
            val r = ws.recording ?: throw IllegalArgumentException("Escolha o vídeo")
            val tl = ws.track?.timeline ?: throw IllegalArgumentException("Escolha a trilha")
            val start = ws.startEpochMs ?: throw IllegalArgumentException("Sem hora de início")
            val encoder = list.getOrNull(b.optInt("encoder", 0)) ?: list.first()
            val fromMs = b.optLong("fromMs", 0).coerceIn(0, r.probe.durationMs)
            val toMs = b.optLong("toMs", r.probe.durationMs).coerceIn(fromMs, r.probe.durationMs)
            require(toMs > fromMs) { "Trecho vazio" }
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ws.zone).format(Instant.now())
            ws.outDir.mkdirs()
            RenderJob(
                videos = r.chapters, timeline = tl, videoStartEpochMs = start,
                out = File(ws.outDir, "render_${r.name}_$stamp.mp4"),
                fromMs = fromMs, durationMs = toMs - fromMs,
                layout = ws.layout(), tiles = ws.tiles(), encoder = encoder,
                resolution = when (b.optString("res", "ORIGINAL")) {
                    "P1080" -> OutputResolution.P1080
                    "P2160" -> OutputResolution.P2160
                    else -> OutputResolution.ORIGINAL
                },
                hudFps = b.optInt("hudFps", 10).coerceIn(1, 60),
            )
        }
        val t = RenderTask(job.out, job.durationMs ?: 0)
        task = t
        renderThread.execute {
            try {
                t.result = HudVideoRender.run(job, t.control)
            } catch (_: RenderCancelled) {
                t.error = "Cancelada"
            } catch (e: Exception) {
                t.error = e.message ?: e.javaClass.simpleName
            } finally {
                t.finished = true
            }
        }
        return state()
    }

    /** Layout vindo do editor da página: `{widgets: [{widget, enabled, x, y, scale, style}]}`. */
    private fun parseLayout(b: JSONObject): HudLayout {
        val list = b.getJSONArray("widgets")
        val placements = (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            val widget = HudWidget.valueOf(o.getString("widget"))
            WidgetPlacement(
                widget, o.optBoolean("enabled", true),
                o.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f), o.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                o.optDouble("scale", 1.0).toFloat().coerceIn(HudLayout.MIN_SCALE, HudLayout.MAX_SCALE),
                o.optString("style").let { st -> widget.styles.firstOrNull { it.name == st } ?: widget.styles.first() },
            )
        }
        return HudLayout(placements, synchronized(ws) { ws.layout().theme })
    }

    /** Arquivo com suporte a `Range` (o navegador pula no vídeo pedindo pedaços). */
    private fun sendFile(ex: HttpExchange, f: File, type: String) {
        val len = f.length()
        val range = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d*)-(\\d*)").matchEntire(it.trim()) }
        var start = 0L
        var end = len - 1
        if (range != null) {
            val (a, b) = range.destructured
            if (a.isEmpty()) { start = (len - (b.toLongOrNull() ?: 0)).coerceAtLeast(0) } else { start = a.toLong(); b.toLongOrNull()?.let { end = minOf(it, len - 1) } }
            if (start >= len || start > end) {
                ex.responseHeaders.add("Content-Range", "bytes */$len")
                ex.sendResponseHeaders(416, -1)
                return
            }
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/$len")
        }
        ex.responseHeaders.add("Content-Type", type)
        ex.responseHeaders.add("Accept-Ranges", "bytes")
        ex.responseHeaders.add("Cache-Control", "no-store")
        val count = end - start + 1
        ex.sendResponseHeaders(if (range != null) 206 else 200, count)
        try {
            ex.responseBody.use { out ->
                java.io.RandomAccessFile(f, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray(256 * 1024)
                    var left = count
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        left -= n
                    }
                }
            }
        } catch (_: java.io.IOException) {
            // O navegador cancela pedidos de vídeo o tempo todo (ao pular): não é erro.
        }
    }

    private fun download(ex: HttpExchange, name: String) {
        val decoded = URLDecoder.decode(name, Charsets.UTF_8)
        val root = ws.outDir.canonicalFile
        val f = File(root, decoded).canonicalFile
        if (f.parentFile != root || !f.isFile || f.extension != "mp4") {
            send(ex, 404, "text/plain; charset=utf-8", "não encontrado".toByteArray())
            return
        }
        ex.responseHeaders.add("Content-Type", "video/mp4")
        ex.responseHeaders.add("Content-Disposition", "attachment; filename=\"${f.name}\"")
        ex.sendResponseHeaders(200, f.length())
        ex.responseBody.use { out -> f.inputStream().use { it.copyTo(out) } }
    }

    // ---------------- HTTP ----------------

    private fun body(ex: HttpExchange): JSONObject {
        val text = ex.requestBody.readNBytes(MAX_JSON_BYTES).toString(Charsets.UTF_8)
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun query(ex: HttpExchange): Map<String, String> =
        ex.requestURI.rawQuery?.split('&')?.mapNotNull { kv ->
            val i = kv.indexOf('=')
            if (i <= 0) null else URLDecoder.decode(kv.substring(0, i), Charsets.UTF_8) to URLDecoder.decode(kv.substring(i + 1), Charsets.UTF_8)
        }?.toMap().orEmpty()

    private fun redirect(ex: HttpExchange, location: String) {
        ex.responseHeaders.add("Location", location)
        ex.responseHeaders.add("Cache-Control", "no-store")
        ex.sendResponseHeaders(302, -1)
    }

    private fun json(ex: HttpExchange, o: JSONObject, code: Int = 200) =
        send(ex, code, "application/json; charset=utf-8", o.toString().toByteArray())

    private fun static(ex: HttpExchange, resource: String, type: String) {
        val bytes = checkNotNull(WebServer::class.java.getResourceAsStream(resource)) { "recurso $resource ausente" }.use { it.readBytes() }
        send(ex, 200, type, bytes)
    }

    private fun send(ex: HttpExchange, code: Int, type: String, bytes: ByteArray) {
        ex.responseHeaders.add("Content-Type", type)
        ex.responseHeaders.add("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private companion object {
        const val MAX_JSON_BYTES = 1 shl 20
        const val MAX_TRACK_BYTES = 64 shl 20
        const val DAY_SEC = 86_400L
    }
}
