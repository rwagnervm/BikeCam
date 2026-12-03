package com.bikecam.gopro

import com.bikecam.telemetry.ble.LinkState

/** Estado da GoPro em uma linha, para telas e notificações. */
fun goProStatusText(gp: GoProState): String = buildString {
    append(
        when (gp.link) {
            LinkState.CONNECTED -> "conectada"
            LinkState.CONNECTING -> "conectando…"
            LinkState.RECONNECTING -> "procurando a câmera…"
            LinkState.DISCONNECTED -> "desconectada"
        },
    )
    if (gp.ready) {
        gp.batteryPercent?.let { append(" · bateria ").append(it).append('%') }
        if (gp.encoding) append(" · gravando")
    }
}
