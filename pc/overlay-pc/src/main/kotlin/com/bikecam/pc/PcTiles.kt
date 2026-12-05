package com.bikecam.pc

import com.bikecam.hud.HudImage
import com.bikecam.hud.MapBackground
import com.bikecam.hud.MapLook
import com.bikecam.hud.TileSource
import org.jetbrains.skia.Image
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** De onde vêm os tiles de um fundo de mapa (os mesmos do celular). [url] nunca vai para o log: leva a chave. */
class PcTileProvider(
    val cacheName: String,
    val attribution: String,
    val look: MapLook,
    val fileExtension: String,
    val tileSizePx: Int,
    val url: (z: Int, x: Int, y: Int) -> String,
) {
    companion object {
        /** Ruas do OpenStreetMap, seguindo a política de uso: User-Agent próprio, cache e nada de pré-carga em massa. */
        val OSM = PcTileProvider("tiles", "© OpenStreetMap", MapLook.MUTED, ".png", 256) { z, x, y ->
            "https://tile.openstreetmap.org/$z/$x/$y.png"
        }

        /** Satélite do MapTiler (chave própria; plano grátis só para uso não comercial). */
        fun mapTilerSatellite(key: String) = PcTileProvider(
            "tiles-satellite", "© MapTiler © OpenStreetMap contributors", MapLook.NATURAL, ".jpg", 512,
        ) { z, x, y -> "https://api.maptiler.com/tiles/satellite-v2/$z/$x/$y.jpg?key=$key" }

        /** O fundo escolhido; null para [MapBackground.NONE] ou satélite sem chave. */
        fun of(bg: MapBackground, mapTilerKey: String?): PcTileProvider? = when (bg) {
            MapBackground.NONE -> null
            MapBackground.STREETS -> OSM
            MapBackground.SATELLITE -> mapTilerKey?.takeIf { it.isNotBlank() }?.let(::mapTilerSatellite)
        }
    }
}

/**
 * Tiles com cache em memória e em disco ([dir]/<cacheName>/z/x/y), como o `TileCache` do celular.
 * Sem internet, usa o que estiver em cache; no pior caso o mapa mostra só a trilha.
 */
class PcTileCache(dir: File, private val provider: PcTileProvider) : TileSource {
    private val root = File(dir, provider.cacheName)
    private val memory = object : LinkedHashMap<Long, SkiaImage>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, SkiaImage>?) = size > MEMORY_TILES
    }
    private val pending = ConcurrentHashMap<Long, CountDownLatch>()
    private val failedAt = ConcurrentHashMap<Long, Long>()
    private val executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "overlay-pc-tiles").apply { isDaemon = true } }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build()

    override val attribution: String get() = provider.attribution
    override val look: MapLook get() = provider.look

    @Volatile override var tileSizePx: Int = provider.tileSizePx
        private set

    override fun tile(z: Int, x: Int, y: Int): HudImage? {
        val k = keyOf(z, x, y) ?: return null
        mem(k)?.let { return it }
        request(k, z, wrap(z, x), y)
        return null
    }

    override fun peek(z: Int, x: Int, y: Int): HudImage? = keyOf(z, x, y)?.let(::mem)

    override fun await(z: Int, x: Int, y: Int, timeoutMs: Long): HudImage? {
        val k = keyOf(z, x, y) ?: return null
        mem(k)?.let { return it }
        val latch = request(k, z, wrap(z, x), y) ?: return null
        if (timeoutMs > 0) latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return mem(k)
    }

    private fun mem(k: Long): SkiaImage? = synchronized(memory) { memory[k] }

    private fun wrap(z: Int, x: Int): Int {
        val n = 1 shl z
        return ((x % n) + n) % n
    }

    private fun keyOf(z: Int, x: Int, y: Int): Long? {
        if (y !in 0 until (1 shl z)) return null
        return (z.toLong() shl 50) or (wrap(z, x).toLong() shl 25) or y.toLong()
    }

    private fun request(k: Long, z: Int, x: Int, y: Int): CountDownLatch? {
        pending[k]?.let { return it }
        val failed = failedAt[k]
        if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) return null
        val latch = CountDownLatch(1)
        pending.putIfAbsent(k, latch)?.let { return it }
        executor.execute { load(k, z, x, y) }
        return latch
    }

    private fun load(k: Long, z: Int, x: Int, y: Int) {
        try {
            val file = File(root, "$z/$x/$y${provider.fileExtension}")
            var img = if (file.exists()) decode(file) else null
            if (img == null) {
                img = if (download(z, x, y, file)) decode(file) else null
                if (img == null) failedAt[k] = System.currentTimeMillis() else failedAt.remove(k)
            }
            if (img != null) {
                tileSizePx = img.width
                synchronized(memory) { memory[k] = img }
            }
        } catch (e: Exception) {
            System.err.println("tile ${provider.cacheName} $z/$x/$y: ${e.javaClass.simpleName}")
            failedAt[k] = System.currentTimeMillis()
        } finally {
            pending.remove(k)?.countDown()
        }
    }

    private fun decode(file: File): SkiaImage? = try {
        Image.makeFromEncoded(file.readBytes()).takeIf { it.width > 0 && it.width == it.height }?.let(::SkiaImage)
    } catch (_: Exception) {
        null
    }

    private fun download(z: Int, x: Int, y: Int, target: File): Boolean {
        val req = HttpRequest.newBuilder(URI(provider.url(z, x, y)))
            .timeout(Duration.ofSeconds(8))
            .header("User-Agent", USER_AGENT)
            .build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if (res.statusCode() != 200) {
            System.err.println("tile ${provider.cacheName} $z/$x/$y: HTTP ${res.statusCode()}")
            return false
        }
        target.parentFile?.mkdirs()
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(res.body())
        return tmp.renameTo(target)
    }

    private companion object {
        const val USER_AGENT = "BikeCamOverlayPC/0.3 (cycling video overlay; personal use)"
        const val MEMORY_TILES = 160
        const val RETRY_MS = 30_000L
    }
}
