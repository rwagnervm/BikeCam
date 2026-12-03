package com.bikecam.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.bikecam.hud.HudLayout
import com.bikecam.hud.MapBackground
import com.bikecam.telemetry.ble.SensorType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class VideoQuality(val label: String) { SD("480p"), HD("720p"), FHD("1080p"), UHD("4K") }

/**
 * Estabilização da câmera. [VIDEO] = estabilização eletrônica (EIS) só no arquivo gravado;
 * [PREVIEW] = modo "prévia estabilizada" do Android 13+, que estabiliza a tela e o vídeo juntos.
 * Em ambos o estabilizador óptico (OIS) fica ligado quando a lente tem.
 */
enum class Stabilization(val label: String) { OFF("Desligada"), VIDEO("Vídeo (EIS)"), PREVIEW("Vídeo + prévia") }

data class PairedSensor(val address: String, val name: String, val type: SensorType) {
    fun encode() = "${type.name}|$address|$name"

    companion object {
        fun decode(s: String): PairedSensor? {
            val parts = s.split('|', limit = 3)
            if (parts.size != 3) return null
            val type = runCatching { SensorType.valueOf(parts[0]) }.getOrNull() ?: return null
            return PairedSensor(parts[1], parts[2], type)
        }
    }
}

data class AppSettings(
    val quality: VideoQuality = VideoQuality.FHD,
    val fps: Int = 30,
    val orientation: MountOrientation = MountOrientation.LANDSCAPE,
    val wheelCircumferenceMm: Int = 2105,
    val recordAudio: Boolean = false,
    val simulate: Boolean = false,
    val dimWhileRecording: Boolean = true,
    val pairedSensors: Set<PairedSensor> = emptySet(),
    /** Modo economia: sem imagem da câmera na tela, só números grandes em fundo preto. */
    val ecoMode: Boolean = false,
    /** Fundo do mini-mapa (ruas e satélite usam internet; sem fundo, só a trilha). */
    val mapBackground: MapBackground = MapBackground.STREETS,
    /** Divide o vídeo em arquivos de N minutos (0 = um arquivo só). */
    val segmentMinutes: Int = 0,
    val stabilization: Stabilization = Stabilization.VIDEO,
    /** Fotos com o modo de máxima qualidade da câmera (um pouco mais lento para disparar). */
    val photoMaxQuality: Boolean = true,
    /** Vol+ inicia/para a gravação e Vol− tira foto, na tela de gravação. */
    val volumeKeys: Boolean = true,
    /** A foto do Vol− leva o HUD carimbado (senão, foto limpa). */
    val volumeDownStamped: Boolean = true,
    /** Vibração e som ao iniciar/parar a gravação e ao salvar fotos (tela não visível no guidão). */
    val actionFeedback: Boolean = true,
    private val hudLandscape: String? = null,
    private val hudPortrait: String? = null,
) {
    /** Layout do HUD salvo para a orientação (ou o padrão). */
    fun hudLayout(o: MountOrientation = orientation): HudLayout =
        HudLayout.decode(if (o == MountOrientation.LANDSCAPE) hudLandscape else hudPortrait, o)

    companion object {
        val SEGMENT_OPTIONS = listOf(0, 5, 10, 15, 30)
    }
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private object K {
        val QUALITY = stringPreferencesKey("quality")
        val FPS = intPreferencesKey("fps")
        val ORIENTATION = stringPreferencesKey("orientation")
        val WHEEL = intPreferencesKey("wheel_mm")
        val AUDIO = booleanPreferencesKey("audio")
        val SIMULATE = booleanPreferencesKey("simulate")
        val DIM = booleanPreferencesKey("dim")
        val SENSORS = stringSetPreferencesKey("sensors")
        val ECO = booleanPreferencesKey("eco")
        /** Versões sem o satélite guardavam só liga/desliga (OpenStreetMap). */
        val MAP_TILES = booleanPreferencesKey("map_tiles")
        val MAP_BACKGROUND = stringPreferencesKey("map_background")
        val SEGMENT_MIN = intPreferencesKey("segment_min")
        val STABILIZATION = stringPreferencesKey("stabilization")
        val PHOTO_MAX_QUALITY = booleanPreferencesKey("photo_max_quality")
        val VOLUME_KEYS = booleanPreferencesKey("volume_keys")
        val VOLUME_DOWN_STAMPED = booleanPreferencesKey("volume_down_stamped")
        val FEEDBACK = booleanPreferencesKey("action_feedback")
        val HUD_LANDSCAPE = stringPreferencesKey("hud_landscape")
        val HUD_PORTRAIT = stringPreferencesKey("hud_portrait")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { it.toSettings() }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            quality = this[K.QUALITY]?.let { runCatching { VideoQuality.valueOf(it) }.getOrNull() } ?: d.quality,
            fps = this[K.FPS] ?: d.fps,
            orientation = this[K.ORIENTATION]?.let { runCatching { MountOrientation.valueOf(it) }.getOrNull() } ?: d.orientation,
            wheelCircumferenceMm = this[K.WHEEL] ?: d.wheelCircumferenceMm,
            recordAudio = this[K.AUDIO] ?: d.recordAudio,
            simulate = this[K.SIMULATE] ?: d.simulate,
            dimWhileRecording = this[K.DIM] ?: d.dimWhileRecording,
            pairedSensors = this[K.SENSORS].orEmpty().mapNotNull(PairedSensor::decode).toSet(),
            ecoMode = this[K.ECO] ?: d.ecoMode,
            mapBackground = this[K.MAP_BACKGROUND]?.let { runCatching { MapBackground.valueOf(it) }.getOrNull() }
                ?: if (this[K.MAP_TILES] == false) MapBackground.NONE else d.mapBackground,
            segmentMinutes = this[K.SEGMENT_MIN] ?: d.segmentMinutes,
            stabilization = this[K.STABILIZATION]?.let { runCatching { Stabilization.valueOf(it) }.getOrNull() } ?: d.stabilization,
            photoMaxQuality = this[K.PHOTO_MAX_QUALITY] ?: d.photoMaxQuality,
            volumeKeys = this[K.VOLUME_KEYS] ?: d.volumeKeys,
            volumeDownStamped = this[K.VOLUME_DOWN_STAMPED] ?: d.volumeDownStamped,
            actionFeedback = this[K.FEEDBACK] ?: d.actionFeedback,
            hudLandscape = this[K.HUD_LANDSCAPE],
            hudPortrait = this[K.HUD_PORTRAIT],
        )
    }

    suspend fun setQuality(q: VideoQuality) = context.dataStore.edit { it[K.QUALITY] = q.name }
    suspend fun setFps(fps: Int) = context.dataStore.edit { it[K.FPS] = fps }
    suspend fun setOrientation(o: MountOrientation) = context.dataStore.edit { it[K.ORIENTATION] = o.name }
    suspend fun setWheelCircumference(mm: Int) = context.dataStore.edit { it[K.WHEEL] = mm.coerceIn(1000, 3000) }
    suspend fun setRecordAudio(on: Boolean) = context.dataStore.edit { it[K.AUDIO] = on }
    suspend fun setSimulate(on: Boolean) = context.dataStore.edit { it[K.SIMULATE] = on }
    suspend fun setDimWhileRecording(on: Boolean) = context.dataStore.edit { it[K.DIM] = on }
    suspend fun setEcoMode(on: Boolean) = context.dataStore.edit { it[K.ECO] = on }
    suspend fun setMapBackground(bg: MapBackground) = context.dataStore.edit { it[K.MAP_BACKGROUND] = bg.name }
    suspend fun setSegmentMinutes(min: Int) = context.dataStore.edit { it[K.SEGMENT_MIN] = min.coerceIn(0, 120) }
    suspend fun setStabilization(m: Stabilization) = context.dataStore.edit { it[K.STABILIZATION] = m.name }
    suspend fun setPhotoMaxQuality(on: Boolean) = context.dataStore.edit { it[K.PHOTO_MAX_QUALITY] = on }
    suspend fun setVolumeKeys(on: Boolean) = context.dataStore.edit { it[K.VOLUME_KEYS] = on }
    suspend fun setVolumeDownStamped(on: Boolean) = context.dataStore.edit { it[K.VOLUME_DOWN_STAMPED] = on }
    suspend fun setActionFeedback(on: Boolean) = context.dataStore.edit { it[K.FEEDBACK] = on }

    /** null volta ao layout padrão da orientação. */
    suspend fun setHudLayout(o: MountOrientation, layout: HudLayout?) = context.dataStore.edit {
        val key = if (o == MountOrientation.LANDSCAPE) K.HUD_LANDSCAPE else K.HUD_PORTRAIT
        if (layout == null) it.remove(key) else it[key] = layout.encode()
    }

    suspend fun addSensor(s: PairedSensor) = context.dataStore.edit { p ->
        val current = p[K.SENSORS].orEmpty().mapNotNull(PairedSensor::decode).filterNot { it.address == s.address }
        p[K.SENSORS] = (current + s).map { it.encode() }.toSet()
    }

    suspend fun removeSensor(address: String) = context.dataStore.edit { p ->
        p[K.SENSORS] = p[K.SENSORS].orEmpty().mapNotNull(PairedSensor::decode).filterNot { it.address == address }
            .map { it.encode() }.toSet()
    }
}
