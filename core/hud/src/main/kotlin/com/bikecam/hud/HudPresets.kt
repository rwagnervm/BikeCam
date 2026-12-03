package com.bikecam.hud

import com.bikecam.hud.HudWidget.ALTITUDE
import com.bikecam.hud.HudWidget.AVG_SPEED
import com.bikecam.hud.HudWidget.CADENCE
import com.bikecam.hud.HudWidget.CLOCK
import com.bikecam.hud.HudWidget.DISTANCE
import com.bikecam.hud.HudWidget.ELEVATION_GAIN
import com.bikecam.hud.HudWidget.ELEVATION_PROFILE
import com.bikecam.hud.HudWidget.GRADE
import com.bikecam.hud.HudWidget.HEART_RATE
import com.bikecam.hud.HudWidget.MAP
import com.bikecam.hud.HudWidget.POWER
import com.bikecam.hud.HudWidget.ROUTE
import com.bikecam.hud.HudWidget.SPEED
import com.bikecam.hud.HudWidget.TEMPERATURE
import com.bikecam.settings.MountOrientation

/** Modelos prontos de layout. O primeiro é o padrão do app. */
enum class HudPreset(val label: String, private val theme: HudTheme) {
    COLUMN("Coluna com barras", HudTheme.WHITE),
    GAUGES("Arcos de traços", HudTheme.RED),
    TRAIL("Trilha e perfil", HudTheme.CYAN);

    /**
     * Para a gravação ao vivo: os mostradores só de renderização ficam desligados, e os lugares de
     * destaque que sobrariam vazios vão para outros (o arco da potência para a velocidade, o traçado
     * da rota para o mapa).
     */
    fun live(orientation: MountOrientation): HudLayout {
        val all = placements(orientation)
        val power = all.first { it.widget == POWER }
        val route = all.first { it.widget == ROUTE }
        return HudLayout(
            all.map {
                when {
                    it.widget.renderOnly -> it.copy(enabled = false)
                    it.widget == SPEED && this == GAUGES -> it.copy(x = power.x, y = power.y, scale = power.scale, style = power.style)
                    it.widget == MAP && !it.enabled -> it.copy(enabled = true, x = route.x, y = route.y)
                    else -> it
                }
            },
            theme,
        )
    }

    /** Para o vídeo com HUD, em que a rota inteira é conhecida. */
    fun render(orientation: MountOrientation): HudLayout = HudLayout(placements(orientation), theme)

    private fun placements(orientation: MountOrientation): List<WidgetPlacement> = when (orientation) {
        MountOrientation.LANDSCAPE -> landscape()
        MountOrientation.PORTRAIT -> portrait()
    }

    private fun landscape(): List<WidgetPlacement> = when (this) {
        COLUMN -> listOf(
            on(SPEED, 0.075f, 0.125f, 1.3f, HudStyle.BAR),
            on(HEART_RATE, 0.075f, 0.29f, 1.3f, HudStyle.BAR),
            on(CADENCE, 0.075f, 0.455f, 1.3f, HudStyle.BAR),
            on(POWER, 0.075f, 0.62f, 1.3f, HudStyle.BAR),
            on(ELEVATION_PROFILE, 0.165f, 0.90f, 1.1f, HudStyle.COMPACT),
            on(MAP, 0.925f, 0.16f, 1f, HudStyle.ROUND),
            on(ROUTE, 0.925f, 0.50f, 1.1f),
            on(GRADE, 0.94f, 0.78f, 0.7f),
            on(ALTITUDE, 0.935f, 0.95f, 0.6f),
            on(ELEVATION_GAIN, 0.835f, 0.95f, 0.6f),
            on(AVG_SPEED, 0.72f, 0.95f, 0.6f),
            on(DISTANCE, 0.575f, 0.95f, 0.6f),
            on(CLOCK, 0.445f, 0.95f, 0.6f),
            on(TEMPERATURE, 0.81f, 0.06f, 0.6f),
        )
        GAUGES -> listOf(
            on(POWER, 0.755f, 0.13f, 1.2f, HudStyle.GAUGE),
            on(CADENCE, 0.905f, 0.13f, 1.2f, HudStyle.GAUGE),
            on(SPEED, 0.76f, 0.30f, 1f),
            on(HEART_RATE, 0.91f, 0.30f, 1f),
            on(DISTANCE, 0.10f, 0.07f, 0.6f),
            on(ROUTE, 0.11f, 0.22f, 1.1f),
            on(TEMPERATURE, 0.06f, 0.38f, 0.5f),
            on(CLOCK, 0.15f, 0.38f, 0.5f),
            on(GRADE, 0.94f, 0.80f, 0.7f),
            on(ELEVATION_GAIN, 0.84f, 0.80f, 0.5f),
            on(ELEVATION_PROFILE, 0.5f, 1f, 1f, HudStyle.WIDE),
            off(ALTITUDE, 0.75f, 0.80f, 0.5f),
            off(AVG_SPEED, 0.64f, 0.80f, 0.5f),
            off(MAP, 0.11f, 0.55f, 1f, HudStyle.ROUND),
        )
        TRAIL -> listOf(
            on(HEART_RATE, 0.07f, 0.56f, 0.8f),
            on(CADENCE, 0.07f, 0.72f, 0.85f, HudStyle.ARC),
            on(SPEED, 0.18f, 0.72f, 0.85f, HudStyle.ARC),
            on(POWER, 0.29f, 0.72f, 0.85f, HudStyle.ARC),
            on(DISTANCE, 0.43f, 0.78f, 0.7f),
            on(GRADE, 0.94f, 0.76f, 0.6f),
            on(ELEVATION_GAIN, 0.84f, 0.76f, 0.5f),
            on(ROUTE, 0.91f, 0.18f, 1.2f),
            on(ELEVATION_PROFILE, 0.5f, 1f, 1f, HudStyle.WIDE),
            on(CLOCK, 0.06f, 0.96f, 0.5f),
            on(TEMPERATURE, 0.14f, 0.96f, 0.5f),
            off(ALTITUDE, 0.74f, 0.76f, 0.5f),
            off(AVG_SPEED, 0.63f, 0.76f, 0.5f),
            off(MAP, 0.91f, 0.45f, 1f, HudStyle.ROUND),
        )
    }

    private fun portrait(): List<WidgetPlacement> = when (this) {
        COLUMN -> listOf(
            on(CLOCK, 0.14f, 0.04f, 0.7f),
            on(TEMPERATURE, 0.42f, 0.04f, 0.6f),
            on(MAP, 0.84f, 0.10f, 1f, HudStyle.ROUND),
            on(ROUTE, 0.84f, 0.28f, 1f),
            on(SPEED, 0.15f, 0.13f, 1.3f, HudStyle.BAR),
            on(HEART_RATE, 0.15f, 0.23f, 1.3f, HudStyle.BAR),
            on(CADENCE, 0.15f, 0.33f, 1.3f, HudStyle.BAR),
            on(POWER, 0.15f, 0.43f, 1.3f, HudStyle.BAR),
            on(GRADE, 0.15f, 0.80f, 0.8f),
            on(ALTITUDE, 0.50f, 0.80f, 0.7f),
            on(ELEVATION_GAIN, 0.82f, 0.80f, 0.7f),
            on(DISTANCE, 0.25f, 0.86f, 0.8f),
            on(AVG_SPEED, 0.75f, 0.86f, 0.8f),
            on(ELEVATION_PROFILE, 0.5f, 0.94f, 1.6f, HudStyle.COMPACT),
        )
        GAUGES -> listOf(
            on(ROUTE, 0.20f, 0.13f, 1f),
            on(DISTANCE, 0.20f, 0.04f, 0.6f),
            on(CLOCK, 0.82f, 0.04f, 0.6f),
            on(TEMPERATURE, 0.84f, 0.08f, 0.5f),
            on(POWER, 0.22f, 0.71f, 1.3f, HudStyle.GAUGE),
            on(CADENCE, 0.78f, 0.71f, 1.3f, HudStyle.GAUGE),
            on(SPEED, 0.50f, 0.71f, 1f),
            on(HEART_RATE, 0.22f, 0.81f, 0.9f),
            on(GRADE, 0.82f, 0.82f, 0.8f),
            on(ELEVATION_GAIN, 0.52f, 0.81f, 0.6f),
            on(ELEVATION_PROFILE, 0.5f, 1f, 1.2f, HudStyle.WIDE),
            off(ALTITUDE, 0.5f, 0.86f, 0.6f),
            off(AVG_SPEED, 0.5f, 0.65f, 0.6f),
            off(MAP, 0.84f, 0.18f, 1f, HudStyle.ROUND),
        )
        TRAIL -> listOf(
            on(ROUTE, 0.82f, 0.11f, 1.1f),
            on(HEART_RATE, 0.15f, 0.65f, 0.9f),
            on(CADENCE, 0.16f, 0.75f, 1.1f, HudStyle.ARC),
            on(SPEED, 0.48f, 0.75f, 1.1f, HudStyle.ARC),
            on(POWER, 0.80f, 0.75f, 1.1f, HudStyle.ARC),
            on(DISTANCE, 0.24f, 0.845f, 0.8f),
            on(GRADE, 0.84f, 0.845f, 0.7f),
            on(ELEVATION_GAIN, 0.60f, 0.845f, 0.6f),
            on(ELEVATION_PROFILE, 0.5f, 1f, 1.2f, HudStyle.WIDE),
            on(CLOCK, 0.13f, 0.04f, 0.6f),
            on(TEMPERATURE, 0.13f, 0.08f, 0.6f),
            off(ALTITUDE, 0.5f, 0.65f, 0.6f),
            off(AVG_SPEED, 0.8f, 0.65f, 0.6f),
            off(MAP, 0.84f, 0.30f, 1f, HudStyle.ROUND),
        )
    }

    private fun on(w: HudWidget, x: Float, y: Float, scale: Float, style: HudStyle = w.styles.first()) =
        WidgetPlacement(w, true, x, y, scale, style)

    private fun off(w: HudWidget, x: Float, y: Float, scale: Float, style: HudStyle = w.styles.first()) =
        WidgetPlacement(w, false, x, y, scale, style)
}
