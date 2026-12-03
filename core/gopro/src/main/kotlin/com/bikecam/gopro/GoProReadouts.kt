package com.bikecam.gopro

import java.util.Locale

/** Situação do cartão de memória (status 33, int8 com sinal). */
enum class SdCardStatus(val code: Int, val label: String, val problem: Boolean) {
    UNKNOWN(-1, "?", false),
    OK(0, "OK", false),
    FULL(1, "cheio", true),
    REMOVED(2, "sem cartão", true),
    FORMAT_ERROR(3, "erro (formatar)", true),
    BUSY(4, "ocupado", false),
    SWAPPED(8, "trocado", false),
    ;

    companion object {
        /** [raw] como chega no status (1 byte sem sinal: 0xFF = -1). */
        fun fromStatus(raw: Long): SdCardStatus {
            val code = raw.toByte().toInt()
            return entries.firstOrNull { it.code == code } ?: UNKNOWN
        }
    }
}

/** Textos curtos dos números da câmera, para as telas do celular e do relógio. */
object GoProFormat {
    private val ptBr: Locale = Locale.forLanguageTag("pt-BR")

    /** Tempo de gravação: "0:42", "12:05", "1:02:03". */
    fun clock(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(ptBr, "%d:%02d:%02d", h, m, sec) else String.format(ptBr, "%d:%02d", m, sec)
    }

    /** Tempo de vídeo que ainda cabe: "2 h 05 min", "42 min", "< 1 min". */
    fun remaining(seconds: Long): String {
        val min = seconds.coerceAtLeast(0) / 60
        return when {
            min < 1 -> "< 1 min"
            min < 60 -> "$min min"
            else -> String.format(ptBr, "%d h %02d min", min / 60, min % 60)
        }
    }

    /** Espaço livre a partir de KB (base 1024): "58,3 GB", "850 MB". */
    fun space(kb: Long): String {
        val mb = kb.coerceAtLeast(0) / 1024.0
        return if (mb >= 1024) String.format(ptBr, "%.1f GB", mb / 1024) else String.format(ptBr, "%.0f MB", mb)
    }

    /**
     * Segundos gravados agora ([nowMs], relógio do celular), ou null fora da gravação. Parte do último
     * status 13 recebido ([videoSeconds] em [videoSecondsAtMs]) e conta o tempo desde então, para o
     * relógio andar liso entre um aviso e outro; sem ele, conta desde o início da gravação
     * ([encodingSinceMs]).
     */
    fun recordingSeconds(
        encoding: Boolean, videoSeconds: Int?, videoSecondsAtMs: Long, encodingSinceMs: Long, nowMs: Long,
    ): Long? {
        if (!encoding) return null
        return if (videoSeconds != null && videoSecondsAtMs > 0) {
            videoSeconds + (nowMs - videoSecondsAtMs).coerceAtLeast(0) / 1000
        } else {
            (nowMs - encodingSinceMs).coerceAtLeast(0) / 1000
        }
    }
}
