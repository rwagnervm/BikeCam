package com.bikecam.gopro

import java.util.Calendar
import java.util.UUID

/**
 * Partes puras (sem Android) do protocolo BLE do Open GoPro (HERO9 e mais novas):
 * UUIDs, montagem dos comandos e remontagem das respostas que chegam em vários pacotes.
 * Referência: https://gopro.github.io/OpenGoPro/ble/
 */
object GoProProtocol {
    /** Serviço anunciado pelas câmeras GoPro (16 bits, registrado pela GoPro). */
    val ADVERTISED_SERVICE: UUID = UUID.fromString("0000fea6-0000-1000-8000-00805f9b34fb")
    val CONTROL_SERVICE: UUID = ADVERTISED_SERVICE

    private fun gp(n: Int): UUID = UUID.fromString(String.format("b5f9%04x-aa8d-11e3-9046-0002a5d5c51b", n))

    val COMMAND: UUID = gp(0x0072)
    val COMMAND_RESPONSE: UUID = gp(0x0073)
    val SETTINGS: UUID = gp(0x0074)
    val SETTINGS_RESPONSE: UUID = gp(0x0075)
    val QUERY: UUID = gp(0x0076)
    val QUERY_RESPONSE: UUID = gp(0x0077)

    /** Serviço do ponto de acesso Wi-Fi da câmera (para o liveview). */
    val WIFI_AP_SERVICE: UUID = gp(0x0001)
    val WIFI_AP_SSID: UUID = gp(0x0002)
    val WIFI_AP_PASSWORD: UUID = gp(0x0003)

    /** Endereço da câmera na rede Wi-Fi dela e porta UDP do stream de prévia (MPEG-TS/H.264). */
    const val WIFI_HOST = "10.5.5.9"
    const val HTTP_PORT = 8080
    const val PREVIEW_UDP_PORT = 8554
    const val PATH_STREAM_START = "/gopro/camera/stream/start"
    const val PATH_STREAM_STOP = "/gopro/camera/stream/stop"

    // IDs de comando
    const val CMD_SHUTTER = 0x01
    const val CMD_SET_DATE_TIME = 0x0D
    const val CMD_HILIGHT = 0x18
    const val CMD_AP_CONTROL = 0x17

    // IDs de consulta
    const val QUERY_GET_STATUS = 0x13
    const val QUERY_REGISTER_STATUS = 0x53
    const val QUERY_STATUS_PUSH = 0x93

    // IDs de status (tipos conferidos no SDK Python oficial do Open GoPro)
    /** Superaquecendo (booleano). */
    const val STATUS_OVERHEATING = 6
    const val STATUS_BUSY = 8
    const val STATUS_ENCODING = 10

    /** Segundos do vídeo em gravação (int32); 0 fora da gravação. */
    const val STATUS_VIDEO_PROGRESS = 13

    /** Situação do cartão (int8, ver [SdCardStatus]). */
    const val STATUS_PRIMARY_STORAGE = 33

    /** Segundos de vídeo que ainda cabem no cartão com os ajustes atuais (uint32). */
    const val STATUS_REMAINING_VIDEO_SECONDS = 35

    /** Espaço livre no cartão em KB (uint64). */
    const val STATUS_SD_REMAINING_KB = 54
    const val STATUS_BATTERY_PERCENT = 70

    /** Fria demais para continuar gravando (booleano). */
    const val STATUS_COLD = 85

    /** Status acompanhados durante a conexão. */
    val WATCHED_STATUSES = intArrayOf(
        STATUS_OVERHEATING, STATUS_BUSY, STATUS_ENCODING, STATUS_VIDEO_PROGRESS, STATUS_PRIMARY_STORAGE,
        STATUS_REMAINING_VIDEO_SECONDS, STATUS_SD_REMAINING_KB, STATUS_BATTERY_PERCENT, STATUS_COLD,
    )

    /** Ajuste 91 (keep alive) = 66: impede a câmera de desligar sozinha enquanto conectada. */
    const val SETTING_KEEP_ALIVE = 91
    const val KEEP_ALIVE_VALUE = 66

    /** Pacote com cabeçalho "geral" (tamanho em 5 bits). Todos os comandos usados cabem em 31 bytes. */
    private fun packet(vararg payload: Int): ByteArray {
        require(payload.size < 32)
        return ByteArray(payload.size + 1).also { out ->
            out[0] = payload.size.toByte()
            payload.forEachIndexed { i, b -> out[i + 1] = b.toByte() }
        }
    }

    fun shutter(on: Boolean): ByteArray = packet(CMD_SHUTTER, 0x01, if (on) 0x01 else 0x00)

    fun hilight(): ByteArray = packet(CMD_HILIGHT)

    /** Liga/desliga o ponto de acesso Wi-Fi da câmera. */
    fun apControl(on: Boolean): ByteArray = packet(CMD_AP_CONTROL, 0x01, if (on) 0x01 else 0x00)

    fun keepAlive(): ByteArray = packet(SETTING_KEEP_ALIVE, 0x01, KEEP_ALIVE_VALUE)

    /**
     * Instante (epoch ms) em que mandar [setDateTime]: a próxima virada de segundo depois de
     * [minWaitMs]. O comando só leva segundos inteiros; enviado na virada, a câmera fica atrasada só
     * pelo tempo de transmissão, e não por até 1 s. A espera mínima deixa a fila do Bluetooth
     * esvaziar (o comando sai na hora certa, e não atrás de outras escritas).
     */
    fun clockSyncAt(nowMs: Long, minWaitMs: Long = CLOCK_SYNC_MIN_WAIT_MS): Long {
        val earliest = nowMs + minWaitMs
        return Math.floorDiv(earliest + 999, 1000L) * 1000L
    }

    const val CLOCK_SYNC_MIN_WAIT_MS = 300L

    /** Acerta o relógio da câmera com a hora local do celular (o nome/metadado do MP4 fica igual ao GPX). */
    fun setDateTime(cal: Calendar): ByteArray {
        val year = cal.get(Calendar.YEAR)
        return packet(
            CMD_SET_DATE_TIME, 0x07,
            (year shr 8) and 0xFF, year and 0xFF,
            cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND),
        )
    }

    fun registerStatuses(ids: IntArray = WATCHED_STATUSES): ByteArray = packet(QUERY_REGISTER_STATUS, *ids)

    fun getStatuses(ids: IntArray = WATCHED_STATUSES): ByteArray = packet(QUERY_GET_STATUS, *ids)

    /** Resposta de comando/ajuste: `[id, resultado]` (0 = sucesso). */
    data class CommandResponse(val id: Int, val result: Int) {
        val ok get() = result == 0
    }

    fun parseCommandResponse(msg: ByteArray): CommandResponse? {
        if (msg.size < 2) return null
        return CommandResponse(msg[0].toInt() and 0xFF, msg[1].toInt() and 0xFF)
    }

    /**
     * Resposta de consulta de status (0x13, 0x53 ou o aviso assíncrono 0x93):
     * `[id, resultado, (status, tamanho, valor…)*]`. Valores de até 4 bytes, big-endian.
     */
    data class StatusMessage(val queryId: Int, val result: Int, val values: Map<Int, Long>)

    fun parseStatusMessage(msg: ByteArray): StatusMessage? {
        if (msg.size < 2) return null
        val values = LinkedHashMap<Int, Long>()
        var i = 2
        while (i + 2 <= msg.size) {
            val id = msg[i].toInt() and 0xFF
            val len = msg[i + 1].toInt() and 0xFF
            if (i + 2 + len > msg.size) break
            if (len in 1..8) {
                var v = 0L
                for (k in 0 until len) v = (v shl 8) or (msg[i + 2 + k].toLong() and 0xFF)
                values[id] = v
            }
            i += 2 + len
        }
        return StatusMessage(msg[0].toInt() and 0xFF, msg[1].toInt() and 0xFF, values)
    }

    /**
     * Junta os pacotes BLE de uma mensagem. Cabeçalho do primeiro pacote: bit 7 = 0, bits 6-5 =
     * tipo (00: tamanho em 5 bits; 01: 13 bits; 10: 16 bits). Pacotes de continuação começam com
     * bit 7 = 1 e um contador de 4 bits.
     */
    class Assembler {
        private var buffer: ByteArray? = null
        private var filled = 0

        /** Devolve a mensagem completa (sem cabeçalhos) quando o último pacote chega. */
        fun accept(packet: ByteArray): ByteArray? {
            if (packet.isEmpty()) return null
            val h = packet[0].toInt() and 0xFF
            if (h and 0x80 != 0) {
                val buf = buffer ?: return null // continuação sem início: descarta
                append(buf, packet, 1)
            } else {
                val (len, headerSize) = when ((h shr 5) and 0x03) {
                    0 -> (h and 0x1F) to 1
                    1 -> if (packet.size < 2) return null else (((h and 0x1F) shl 8) or (packet[1].toInt() and 0xFF)) to 2
                    2 -> if (packet.size < 3) return null else (((packet[1].toInt() and 0xFF) shl 8) or (packet[2].toInt() and 0xFF)) to 3
                    else -> return null
                }
                buffer = ByteArray(len)
                filled = 0
                append(buffer!!, packet, headerSize)
            }
            val buf = buffer ?: return null
            if (filled < buf.size) return null
            buffer = null
            return buf
        }

        private fun append(buf: ByteArray, packet: ByteArray, from: Int) {
            val n = minOf(packet.size - from, buf.size - filled)
            if (n <= 0) return
            System.arraycopy(packet, from, buf, filled, n)
            filled += n
        }
    }
}
