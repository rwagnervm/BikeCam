package com.bikecam.gopro

/** Uma GoPro salva nos ajustes (endereço BLE + nome anunciado, ex.: "GoPro 1234"). */
data class GoProDevice(val address: String, val name: String) {
    fun encode() = "$address|$name"

    companion object {
        fun decode(s: String?): GoProDevice? {
            val parts = s?.split('|', limit = 2) ?: return null
            if (parts.size != 2 || parts[0].isBlank()) return null
            return GoProDevice(parts[0], parts[1])
        }
    }
}
