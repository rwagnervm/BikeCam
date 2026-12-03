package com.bikecam.hud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** De onde vêm os tiles de um fundo de mapa. [url] nunca vai para o log (pode levar a chave da API). */
class TileProvider(
    /** Nome da pasta do cache em disco. */
    val cacheName: String,
    val attribution: String,
    val look: MapLook,
    /** Extensão dos arquivos no cache em disco (a do OSM é a das versões anteriores, para reaproveitá-lo). */
    val fileExtension: String,
    /** Lado esperado do tile em pixels (confirmado no primeiro tile decodificado). */
    val tileSizePx: Int,
    val url: (z: Int, x: Int, y: Int) -> String,
) {
    companion object {
        /**
         * Ruas do OpenStreetMap. Segue a política de uso do tile.openstreetmap.org: User-Agent
         * identificando o app, cache local e nenhuma pré-carga em massa.
         */
        val OSM = TileProvider("tiles", "© OpenStreetMap", MapLook.MUTED, ".png", 256) { z, x, y -> "https://tile.openstreetmap.org/$z/$x/$y.png" }

        /**
         * Satélite do MapTiler (precisa de chave própria; plano grátis só para uso não comercial): JPEG
         * de 512×512 até o zoom 22, até 8 cm/pixel em áreas urbanas. Os termos pedem o crédito visível
         * e permitem só um cache temporário pessoal no aparelho.
         */
        fun mapTilerSatellite(key: String) = TileProvider(
            "tiles-satellite", "© MapTiler © OpenStreetMap contributors", MapLook.NATURAL, ".jpg", 512,
        ) { z, x, y -> "https://api.maptiler.com/tiles/satellite-v2/$z/$x/$y.jpg?key=$key" }
    }
}

/**
 * Tiles de um [TileProvider] com cache em memória e em disco. Em viagem sem internet o mapa usa o que
 * já estiver em cache e, no pior caso, mostra só a trilha sobre fundo escuro. Só baixa os tiles que
 * aparecem no mini-mapa.
 */
class TileCache(context: Context, private val provider: TileProvider) : TileSource {
    private val dir = File(context.cacheDir, provider.cacheName)
    /** Limitado por bytes: um tile de satélite de 512 px ocupa 4 vezes um de ruas de 256 px. */
    private val memory = object : LruCache<Long, BitmapImage>(MEMORY_BYTES) {
        override fun sizeOf(key: Long, value: BitmapImage) = value.bitmap.byteCount
    }
    /** Tiles em carregamento; o latch é liberado quando a carga termina (com ou sem sucesso). */
    private val pending = ConcurrentHashMap<Long, CountDownLatch>()
    private val failedAt = ConcurrentHashMap<Long, Long>()
    private val executor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "BikeCam-Tiles").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    override val attribution: String get() = provider.attribution
    override val look: MapLook get() = provider.look

    /** O esperado pelo [provider] até o primeiro tile decodificado confirmar. */
    @Volatile override var tileSizePx: Int = provider.tileSizePx
        private set

    init {
        executor.execute { trimDisk() }
    }

    override fun tile(z: Int, x: Int, y: Int): HudImage? {
        val n = 1 shl z
        if (y !in 0 until n) return null
        val wx = ((x % n) + n) % n
        val key = key(z, wx, y)
        memory.get(key)?.let { return it }
        request(key, z, wx, y)
        return null
    }

    override fun peek(z: Int, x: Int, y: Int): HudImage? {
        val n = 1 shl z
        if (y !in 0 until n) return null
        return memory.get(key(z, ((x % n) + n) % n, y))
    }

    override fun await(z: Int, x: Int, y: Int, timeoutMs: Long): HudImage? {
        val n = 1 shl z
        if (y !in 0 until n) return null
        val wx = ((x % n) + n) % n
        val key = key(z, wx, y)
        memory.get(key)?.let { return it }
        val latch = request(key, z, wx, y) ?: return null
        if (timeoutMs > 0) latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return memory.get(key)
    }

    /** Enfileira a carga (uma vez por tile) e devolve o latch; null se falhou há pouco. */
    private fun request(key: Long, z: Int, x: Int, y: Int): CountDownLatch? {
        pending[key]?.let { return it }
        val failed = failedAt[key]
        if (failed != null && SystemClock.elapsedRealtime() - failed < RETRY_MS) return null
        val latch = CountDownLatch(1)
        val existing = pending.putIfAbsent(key, latch)
        if (existing != null) return existing
        executor.execute { load(key, z, x, y) }
        return latch
    }

    private fun key(z: Int, x: Int, y: Int) = (z.toLong() shl 50) or (x.toLong() shl 25) or y.toLong()

    private fun load(key: Long, z: Int, x: Int, y: Int) {
        try {
            val file = File(dir, "$z/$x/$y${provider.fileExtension}")
            var img = if (file.exists()) decode(file) else null
            if (img == null) {
                img = if (download(z, x, y, file)) decode(file) else null
                if (img == null) failedAt[key] = SystemClock.elapsedRealtime() else failedAt.remove(key)
            }
            if (img != null) {
                tileSizePx = img.width
                memory.put(key, img)
            }
        } catch (e: Exception) {
            Log.w(TAG, "tile ${provider.cacheName} $z/$x/$y: ${e.javaClass.simpleName}")
            failedAt[key] = SystemClock.elapsedRealtime()
        } finally {
            pending.remove(key)?.countDown()
        }
    }

    /** PNG, JPEG ou WebP: o BitmapFactory descobre pelo conteúdo. */
    private fun decode(file: File): BitmapImage? =
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
            ?.takeIf { it.width > 0 && it.width == it.height }
            ?.let { BitmapImage(it) }

    private fun download(z: Int, x: Int, y: Int, target: File): Boolean {
        val conn = URL(provider.url(z, x, y)).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 8_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "tile ${provider.cacheName} $z/$x/$y: HTTP ${conn.responseCode}")
                return false
            }
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".tmp")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            return tmp.renameTo(target)
        } finally {
            conn.disconnect()
        }
    }

    /** Mantém o cache em disco abaixo de [DISK_LIMIT_BYTES], apagando os tiles mais antigos. */
    private fun trimDisk() {
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        var total = files.sumOf { it.length() }
        if (total <= DISK_LIMIT_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            total -= f.length()
            f.delete()
            if (total <= DISK_LIMIT_BYTES * 3 / 4) break
        }
    }

    private companion object {
        const val TAG = "BikeCam.Tiles"
        const val USER_AGENT = "BikeCam/0.5 (Android cycling dashcam; personal use)"
        const val MEMORY_BYTES = 24 * 1024 * 1024 // ~190 tiles de 256 px ou ~48 de 512 px, em RGB_565
        const val RETRY_MS = 30_000L
        const val DISK_LIMIT_BYTES = 150L * 1024 * 1024
    }
}

/**
 * Os fundos de mapa do app. Como [TileSource], segue o [background] atual (a gravação ao vivo troca na
 * hora, nos ajustes); [source] dá um fundo fixo (a renderização usa o escolhido ao começar).
 * Sem [mapTilerKey], o satélite fica indisponível e [source] devolve null para ele.
 */
class MapTiles(context: Context, mapTilerKey: String) : TileSource {
    private val streets = TileCache(context, TileProvider.OSM)
    private val satellite = mapTilerKey.takeIf { it.isNotBlank() }?.let { TileCache(context, TileProvider.mapTilerSatellite(it)) }

    val satelliteAvailable: Boolean get() = satellite != null

    @Volatile var background: MapBackground = MapBackground.STREETS

    fun source(bg: MapBackground): TileSource? = when (bg) {
        MapBackground.NONE -> null
        MapBackground.STREETS -> streets
        MapBackground.SATELLITE -> satellite
    }

    private val current: TileSource? get() = source(background)

    override val attribution: String get() = current?.attribution ?: streets.attribution
    override val look: MapLook get() = current?.look ?: MapLook.MUTED
    override val tileSizePx: Int get() = current?.tileSizePx ?: 256

    override fun tile(z: Int, x: Int, y: Int): HudImage? = current?.tile(z, x, y)
    override fun peek(z: Int, x: Int, y: Int): HudImage? = current?.peek(z, x, y)
    override fun await(z: Int, x: Int, y: Int, timeoutMs: Long): HudImage? = current?.await(z, x, y, timeoutMs)
}
