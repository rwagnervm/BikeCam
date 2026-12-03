package com.bikecam.strava

import com.bikecam.importer.ActivitySample
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class StravaActivity(
    val id: Long,
    val name: String,
    val sport: String,
    val startEpochMs: Long,
    val elapsedMs: Long,
    val distanceM: Double,
) {
    val endEpochMs: Long get() = startEpochMs + elapsedMs

    /** A atividade contém algum destes instantes (palpites do início do vídeo)? */
    fun coversAny(epochsMs: List<Long>): Boolean = epochsMs.any { it in startEpochMs..endEpochMs }
}

data class StravaTokens(val access: String, val refresh: String, val expiresAtSec: Long)

/** Leitura das respostas JSON do Strava, sem Android. */
object StravaParser {
    /** Lista de atividades; as sem GPS (esteira, musculação, natação manual) ficam de fora. */
    fun activities(json: String): List<StravaActivity> {
        val a = JSONArray(json)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val start = o.optJSONArray("start_latlng")
            if (start == null || start.length() < 2) return@mapNotNull null
            StravaActivity(
                id = o.getLong("id"),
                name = o.optString("name").ifBlank { "Atividade" },
                sport = o.optString("sport_type").ifBlank { o.optString("type") },
                startEpochMs = Instant.parse(o.getString("start_date")).toEpochMilli(),
                elapsedMs = o.optLong("elapsed_time") * 1000,
                distanceM = o.optDouble("distance", 0.0),
            )
        }
    }

    /**
     * Streams (key_by_type) → amostras com hora absoluta. A velocidade fica de fora de propósito: a do
     * Strava é recalculada e mais ruidosa que a que o RideTimeline tira da posição.
     */
    fun samples(json: String, startEpochMs: Long): List<ActivitySample> {
        val root = JSONObject(json)
        fun data(key: String): JSONArray? = root.optJSONObject(key)?.optJSONArray("data")
        val time = data("time") ?: return emptyList()
        val latlng = data("latlng")
        val alt = data("altitude")
        val dist = data("distance")
        val hr = data("heartrate")
        val cad = data("cadence")
        val watts = data("watts")
        val temp = data("temp")
        fun JSONArray?.num(i: Int): Double? = this?.optDouble(i)?.takeIf { it.isFinite() }
        return (0 until time.length()).mapNotNull { i ->
            val t = time.num(i) ?: return@mapNotNull null
            val p = latlng?.optJSONArray(i)
            val lat = p.num(0)
            val lon = p.num(1)
            val hasPos = lat != null && lon != null
            ActivitySample(
                epochMs = startEpochMs + (t * 1000).toLong(),
                latitude = if (hasPos) lat else null,
                longitude = if (hasPos) lon else null,
                altitudeM = alt.num(i),
                distanceM = dist.num(i),
                heartRateBpm = hr.num(i)?.toInt(),
                cadenceRpm = cad.num(i)?.toInt(),
                powerW = watts.num(i)?.toInt(),
                temperatureC = temp.num(i)?.toFloat(),
            )
        }
    }

    fun tokens(json: String): StravaTokens {
        val o = JSONObject(json)
        return StravaTokens(o.getString("access_token"), o.getString("refresh_token"), o.getLong("expires_at"))
    }

    fun athleteName(json: String): String? = runCatching {
        JSONObject(json).optJSONObject("athlete")?.optString("firstname")?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
