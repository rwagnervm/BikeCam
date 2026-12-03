package com.bikecam.hud

import com.bikecam.settings.MountOrientation
import java.util.Locale

/** Jeito de desenhar um mostrador. Cada [HudWidget] aceita só alguns ([HudWidget.styles]). */
enum class HudStyle(val label: String) {
    NUMBER("Número"),
    BAR("Número com barra"),
    GAUGE("Arco de traços"),
    ARC("Arco liso"),
    ROUND("Redondo"),
    SQUARE("Quadrado"),
    COMPACT("Linha"),
    WIDE("Largura toda"),
}

private val PLAIN = listOf(HudStyle.NUMBER)
private val METER = listOf(HudStyle.NUMBER, HudStyle.BAR, HudStyle.GAUGE, HudStyle.ARC)

/**
 * Mostradores do HUD. Os [renderOnly] dependem de dados que só um arquivo de ciclocomputador traz
 * (potência, temperatura) ou da rota inteira (perfil, traçado): existem só na renderização de vídeo
 * externo. O primeiro de [styles] é o padrão.
 */
enum class HudWidget(val label: String, val renderOnly: Boolean = false, val styles: List<HudStyle> = PLAIN) {
    SPEED("Velocidade", styles = METER),
    AVG_SPEED("Vel. média", styles = METER),
    HEART_RATE("FC", styles = METER),
    CADENCE("Cadência", styles = METER),
    MAP("Mapa", styles = listOf(HudStyle.ROUND, HudStyle.SQUARE)),
    DISTANCE("Distância"),
    CLOCK("Relógio"),
    ALTITUDE("Altitude"),
    GRADE("Inclinação"),
    ELEVATION_GAIN("Ganho elev."),
    POWER("Potência", renderOnly = true, styles = METER),
    TEMPERATURE("Temperatura", renderOnly = true),
    ELEVATION_PROFILE("Perfil de elevação", renderOnly = true, styles = listOf(HudStyle.COMPACT, HudStyle.WIDE)),
    ROUTE("Traçado da rota", renderOnly = true),
}

/** Cores do HUD (ARGB): números, parte cheia dos arcos e barras, linha do trecho percorrido e ponto atual. */
enum class HudTheme(val label: String, val text: Int, val meter: Int, val line: Int, val marker: Int) {
    WHITE("Branco", WHITE_ARGB, WHITE_ARGB, WHITE_ARGB, WHITE_ARGB),
    RED("Branco e vermelho", WHITE_ARGB, 0xFFFF1414.toInt(), WHITE_ARGB, 0xFFFF1414.toInt()),
    CYAN("Ciano", 0xFF00F5EE.toInt(), WHITE_ARGB, 0xFF00F5EE.toInt(), WHITE_ARGB),
    AMBER("Branco e âmbar", WHITE_ARGB, 0xFFFFC107.toInt(), 0xFFFFC107.toInt(), 0xFFFFC107.toInt()),
}

private const val WHITE_ARGB = -1

/** Posição de um mostrador: centro em coordenadas normalizadas (0..1), escala relativa e estilo. */
data class WidgetPlacement(
    val widget: HudWidget,
    val enabled: Boolean,
    val x: Float,
    val y: Float,
    val scale: Float = 1f,
    val style: HudStyle = widget.styles.first(),
)

data class HudLayout(val placements: List<WidgetPlacement>, val theme: HudTheme = HudTheme.WHITE) {

    fun update(widget: HudWidget, change: (WidgetPlacement) -> WidgetPlacement): HudLayout =
        copy(placements = placements.map { if (it.widget == widget) change(it) else it })

    operator fun get(widget: HudWidget): WidgetPlacement? = placements.firstOrNull { it.widget == widget }

    /** Desliga os mostradores fora de [available] (ex.: FC numa trilha sem FC). */
    fun onlyAvailable(available: Set<HudWidget>): HudLayout =
        copy(placements = placements.map { if (it.widget in available) it else it.copy(enabled = false) })

    /** Formato compacto para o DataStore: `THEME,tema;WIDGET,ativo,x,y,escala,estilo;...`. */
    fun encode(): String = "$THEME_KEY,${theme.name};" + placements.joinToString(";") {
        "${it.widget.name},${if (it.enabled) 1 else 0},${it.x},${it.y},${it.scale},${it.style.name}"
    }

    /** JSON para exportar/importar (versão 1). */
    fun toJson(orientation: MountOrientation): String = buildString {
        append("{\n  \"bikecam_layout\": 1,\n  \"orientation\": \"").append(orientation.name)
            .append("\",\n  \"theme\": \"").append(theme.name).append("\",\n  \"widgets\": [\n")
        placements.forEachIndexed { i, p ->
            append("    {\"widget\": \"").append(p.widget.name)
                .append("\", \"enabled\": ").append(p.enabled)
                .append(", \"x\": ").append(fmt(p.x))
                .append(", \"y\": ").append(fmt(p.y))
                .append(", \"scale\": ").append(fmt(p.scale))
                .append(", \"style\": \"").append(p.style.name).append("\"}")
            append(if (i < placements.size - 1) ",\n" else "\n")
        }
        append("  ]\n}\n")
    }

    companion object {
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 2.5f

        private const val THEME_KEY = "THEME"

        private fun fmt(v: Float) = String.format(Locale.US, "%.4f", v)

        /**
         * Lê um layout salvo (os antigos não têm tema nem estilo). Mostradores que não existem mais
         * (ex.: a antiga bússola) são descartados; os novos entram com a posição de [default].
         */
        fun decode(encoded: String?, default: HudLayout): HudLayout {
            if (encoded.isNullOrBlank()) return default
            val items = encoded.split(';')
            val theme = items.firstOrNull { it.startsWith("$THEME_KEY,") }?.let { theme(it.substringAfter(',')) }
            return merge(items.mapNotNull { parse(it) }.distinctBy { it.widget }, theme, default)
        }

        fun decode(encoded: String?, orientation: MountOrientation): HudLayout = decode(encoded, default(orientation))

        private fun theme(name: String?): HudTheme? = HudTheme.entries.firstOrNull { it.name == name }

        private fun merge(parsed: List<WidgetPlacement>, theme: HudTheme?, default: HudLayout): HudLayout {
            if (parsed.isEmpty()) return default
            val missing = default.placements.filter { d -> parsed.none { it.widget == d.widget } }
            return HudLayout(parsed + missing, theme ?: HudTheme.WHITE)
        }

        private fun parse(item: String): WidgetPlacement? {
            val f = item.split(',')
            if (f.size !in 5..6) return null
            val widget = runCatching { HudWidget.valueOf(f[0]) }.getOrNull() ?: return null
            return placement(widget, f[1] == "1", f[2].toFloatOrNull(), f[3].toFloatOrNull(), f[4].toFloatOrNull(), f.getOrNull(5))
        }

        private fun placement(
            widget: HudWidget, enabled: Boolean, x: Float?, y: Float?, scale: Float?, style: String?,
        ): WidgetPlacement? {
            if (x == null || y == null || scale == null || !x.isFinite() || !y.isFinite() || !scale.isFinite()) return null
            return WidgetPlacement(
                widget, enabled, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), scale.coerceIn(MIN_SCALE, MAX_SCALE),
                widget.styles.firstOrNull { it.name == style } ?: widget.styles.first(),
            )
        }

        // `}` escapado: o regex do Android (ICU) recusa `}` solto, o da JVM aceita.
        private val JSON_WIDGET = Regex("""\{[^\{\}]*"widget"\s*:\s*"([A-Z_]+)"[^\{\}]*\}""")
        private fun jsonField(obj: String, key: String): String? =
            Regex(""""$key"\s*:\s*("?)([^",\}\s]+)\1""").find(obj)?.groupValues?.get(2)

        /**
         * Lê o JSON de [toJson]. Mostradores desconhecidos são ignorados e os ausentes vêm de
         * [default]. Retorna null se o texto não for um layout do BikeCam.
         */
        fun fromJson(json: String, default: HudLayout): HudLayout? {
            if (!json.contains("\"bikecam_layout\"")) return null
            val parsed = JSON_WIDGET.findAll(json).mapNotNull { m ->
                val widget = runCatching { HudWidget.valueOf(m.groupValues[1]) }.getOrNull() ?: return@mapNotNull null
                val obj = m.value
                placement(
                    widget,
                    jsonField(obj, "enabled") == "true",
                    jsonField(obj, "x")?.toFloatOrNull(),
                    jsonField(obj, "y")?.toFloatOrNull(),
                    jsonField(obj, "scale")?.toFloatOrNull(),
                    jsonField(obj, "style"),
                )
            }.toList().distinctBy { it.widget }
            if (parsed.isEmpty()) return null
            return merge(parsed, theme(jsonField(json, "theme")), default)
        }

        /** Layout padrão da gravação ao vivo (os mostradores só de renderização ficam desligados). */
        fun default(orientation: MountOrientation): HudLayout = HudPreset.COLUMN.live(orientation)

        /** Layout padrão da renderização: o da gravação ao vivo mais os mostradores novos ligados. */
        fun defaultRender(orientation: MountOrientation): HudLayout = HudPreset.COLUMN.render(orientation)
    }
}
