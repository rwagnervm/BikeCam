package com.bikecam.gopro

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

/**
 * Cliente HTTP da GoPro para os vídeos do cartão. Bloqueante: use fora da thread principal.
 * [open] abre a conexão pela rede da câmera (nos testes, por um servidor local).
 */
class GoProHttp(
    private val open: (URL) -> URLConnection,
    private val base: String = "http://${GoProProtocol.WIFI_HOST}:${GoProProtocol.HTTP_PORT}",
) {
    @Volatile private var downloading: HttpURLConnection? = null
    @Volatile private var aborted = false

    fun list(): List<GoProFile> = GoProMedia.parseList(getText("/gopro/media/list"))

    fun info(path: String): GoProInfo = GoProMedia.parseInfo(getText("/gopro/media/info?path=$path"))

    /** JPEG pequeno do vídeo. */
    fun thumbnail(path: String): ByteArray = get("/gopro/media/thumbnail?path=$path") { it.inputStream.use { s -> s.readBytes() } }

    /** Modo de transferência rápida da câmera (ela mostra um aviso na tela); nem todas têm. */
    fun turbo(on: Boolean) {
        runCatching { getText("/gopro/media/turbo_transfer?p=${if (on) 1 else 0}") }
    }

    /**
     * Baixa [file] para [target], continuando de [partFile] se já houver um pedaço. [onBytes] recebe quanto
     * deste arquivo já está no celular. Lança IOException se falhar ou se [abort] for chamado; o pedaço fica.
     */
    fun download(file: GoProFile, target: File, onBytes: (Long) -> Unit) {
        val part = partFile(target, file)
        part.parentFile?.mkdirs()
        if (part.length() > file.size) part.delete()
        if (part.length() < file.size) {
            val from = part.length()
            val conn = open(URL("$base/videos/DCIM/${file.path}")) as HttpURLConnection
            conn.connectTimeout = CONNECT_MS
            conn.readTimeout = DOWNLOAD_READ_MS
            if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
            downloading = conn
            try {
                if (aborted) throw IOException("Download interrompido")
                val code = conn.responseCode
                val resume = code == HttpURLConnection.HTTP_PARTIAL && from > 0
                if (!resume && code != HttpURLConnection.HTTP_OK) throw httpError(code)
                var done = if (resume) from else 0L
                FileOutputStream(part, resume).use { out ->
                    conn.inputStream.use { input ->
                        val buf = ByteArray(BUFFER)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onBytes(done)
                            if (aborted) throw IOException("Download interrompido")
                        }
                    }
                }
            } finally {
                downloading = null
                conn.disconnect()
            }
        }
        if (part.length() != file.size) throw IOException("O arquivo ${file.name} chegou incompleto")
        target.delete()
        if (!part.renameTo(target)) throw IOException("Não consegui salvar ${target.name}")
    }

    /** Interrompe o download em andamento e os próximos deste cliente. */
    fun abort() {
        aborted = true
        downloading?.disconnect()
    }

    private fun getText(path: String): String = get(path) { it.inputStream.bufferedReader().use { r -> r.readText() } }

    private fun <T> get(path: String, read: (HttpURLConnection) -> T): T {
        val conn = open(URL(base + path)) as HttpURLConnection
        conn.connectTimeout = CONNECT_MS
        conn.readTimeout = READ_MS
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw httpError(code)
            return read(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun httpError(code: Int) = IOException(
        when (code) {
            404 -> "A GoPro não encontrou o arquivo (404)"
            409, 500, 503 -> "A GoPro está ocupada ($code); veja se ela não está gravando nem em um menu"
            else -> "A GoPro recusou o pedido ($code)"
        },
    )

    companion object {
        private const val CONNECT_MS = 5_000
        private const val READ_MS = 10_000
        private const val DOWNLOAD_READ_MS = 20_000
        private const val BUFFER = 1 shl 18

        /** Pedaço já baixado. A hora de criação no nome evita continuar um arquivo homônimo de outro dia. */
        fun partFile(target: File, file: GoProFile) = File(target.parentFile, partName(file))

        fun partName(file: GoProFile) = "${file.name}.${file.createdSec}.part"
    }
}
