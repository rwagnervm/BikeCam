package com.bikecam.telemetry.ble

import java.util.UUID

private fun uuid16(short: Int): UUID =
    UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", short))

object BleUuids {
    val HEART_RATE_SERVICE: UUID = uuid16(0x180D)
    val HEART_RATE_MEASUREMENT: UUID = uuid16(0x2A37)
    val CSC_SERVICE: UUID = uuid16(0x1816)
    val CSC_MEASUREMENT: UUID = uuid16(0x2A5B)

    /**
     * Botão remoto do BikeCam (ex.: ESP32-C6, sketch em `docs/botao-remoto-esp32/`). Serviço
     * próprio de 128 bits; o botão notifica 1 byte por aperto ([RemoteButtonParser]) e o app escreve
     * o estado da gravação (0/1) na característica de estado, para o LED do botão.
     */
    val REMOTE_SERVICE: UUID = UUID.fromString("b1ce0001-0000-4b1c-8a3e-62696b65636d")
    val REMOTE_BUTTON: UUID = UUID.fromString("b1ce0002-0000-4b1c-8a3e-62696b65636d")
    val REMOTE_STATE: UUID = UUID.fromString("b1ce0003-0000-4b1c-8a3e-62696b65636d")
}

enum class SensorType(val label: String) {
    HEART_RATE("Frequência cardíaca"),
    CSC("Velocidade/Cadência"),
    REMOTE("Botão remoto"),
}

/** Ações enviadas pelo botão remoto. */
enum class RemoteEvent { TOGGLE_RECORDING, PHOTO }

object RemoteButtonParser {
    /** 0x01 = iniciar/parar a gravação; 0x02 = foto. */
    fun parse(data: ByteArray): RemoteEvent? = when (data.firstOrNull()?.toInt()?.and(0xFF)) {
        0x01 -> RemoteEvent.TOGGLE_RECORDING
        0x02 -> RemoteEvent.PHOTO
        else -> null
    }
}
