package com.bikecam.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.bikecam.gopro.GoProDevice
import com.bikecam.hud.HudLayout
import com.bikecam.hud.MapBackground
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class AppSettings(
    /** Fundo do mini-mapa (ruas e satélite usam internet; sem fundo, só a trilha). */
    val mapBackground: MapBackground = MapBackground.STREETS,
    /** GoPro pareada, para listar e baixar os vídeos pelo Wi-Fi dela. */
    val goPro: GoProDevice? = null,
    private val renderLandscape: String? = null,
    private val renderPortrait: String? = null,
) {
    /** Layout do HUD no vídeo, por orientação do vídeo (ou o padrão). */
    fun renderLayout(o: MountOrientation): HudLayout =
        HudLayout.decode(if (o == MountOrientation.LANDSCAPE) renderLandscape else renderPortrait, HudLayout.defaultRender(o))
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private object K {
        /** Versões sem o satélite guardavam só liga/desliga (OpenStreetMap). */
        val MAP_TILES = booleanPreferencesKey("map_tiles")
        val MAP_BACKGROUND = stringPreferencesKey("map_background")
        val GOPRO = stringPreferencesKey("gopro")
        val RENDER_LANDSCAPE = stringPreferencesKey("render_landscape")
        val RENDER_PORTRAIT = stringPreferencesKey("render_portrait")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { it.toSettings() }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            mapBackground = this[K.MAP_BACKGROUND]?.let { runCatching { MapBackground.valueOf(it) }.getOrNull() }
                ?: if (this[K.MAP_TILES] == false) MapBackground.NONE else d.mapBackground,
            goPro = GoProDevice.decode(this[K.GOPRO]),
            renderLandscape = this[K.RENDER_LANDSCAPE],
            renderPortrait = this[K.RENDER_PORTRAIT],
        )
    }

    suspend fun setMapBackground(bg: MapBackground) = context.dataStore.edit { it[K.MAP_BACKGROUND] = bg.name }

    /** null esquece a GoPro. */
    suspend fun setGoPro(device: GoProDevice?) = context.dataStore.edit {
        if (device == null) it.remove(K.GOPRO) else it[K.GOPRO] = device.encode()
    }

    /** null volta ao layout padrão de renderização da orientação. */
    suspend fun setRenderLayout(o: MountOrientation, layout: HudLayout?) = context.dataStore.edit {
        val key = if (o == MountOrientation.LANDSCAPE) K.RENDER_LANDSCAPE else K.RENDER_PORTRAIT
        if (layout == null) it.remove(key) else it[key] = layout.encode()
    }
}
