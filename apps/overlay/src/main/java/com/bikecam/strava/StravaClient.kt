package com.bikecam.strava

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bikecam.overlay.BuildConfig
import com.bikecam.importer.ActivitySample
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [configured] = já tem Client ID/Secret ([ownApp] = digitado na tela, e não o que veio no build);
 * [connected] = o usuário autorizou o acesso.
 */
data class StravaState(
    val configured: Boolean = false,
    val ownApp: Boolean = false,
    val connected: Boolean = false,
    val athlete: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

/**
 * Acesso ao Strava (OAuth 2, só leitura). O Client ID/Secret é de um app de API do próprio usuário:
 * digitado na tela ou, no APK de debug pessoal, vindo do local.properties de quem compilou. O
 * repositório e o APK de release não levam segredo, porque vazaria. O digitado tem preferência; ele e os
 * tokens ficam cifrados ([SecretStore]); as trilhas não são gravadas, porque as regras da API
 * limitam guardar os dados.
 */
class StravaClient(private val context: Context) {
    private val store = SecretStore(context, "strava")
    private val refreshLock = Mutex()
    private val _state = MutableStateFlow(
        StravaState(
            configured = ownApp() != null || builtInApp() != null,
            ownApp = ownApp() != null,
            connected = store[REFRESH] != null,
            athlete = store[ATHLETE],
        ),
    )
    val state: StateFlow<StravaState> = _state.asStateFlow()

    fun saveApp(clientId: String, clientSecret: String): Boolean {
        val id = clientId.trim()
        val secret = clientSecret.trim()
        if (!id.matches(Regex("\\d+")) || !secret.matches(Regex("[0-9a-fA-F]{20,}"))) {
            _state.update { it.copy(error = "Confira: o Client ID é só números e o Client Secret é um código longo de letras e números") }
            return false
        }
        store[CLIENT_ID] = id
        store[CLIENT_SECRET] = secret
        _state.update { it.copy(configured = true, ownApp = true, error = null) }
        return true
    }

    /** Apaga tudo deste aparelho, inclusive o Client ID/Secret digitado (volta ao do build, se houver). */
    suspend fun forgetApp() {
        disconnect()
        withContext(Dispatchers.IO) {
            store[CLIENT_ID] = null
            store[CLIENT_SECRET] = null
        }
        _state.update { StravaState(configured = builtInApp() != null) }
    }

    /** Abre o login no app do Strava ou no navegador; a resposta volta em [finishLogin]. */
    fun loginIntent(): Intent {
        val loginState = UUID.randomUUID().toString()
        store[LOGIN_STATE] = loginState
        val uri = Uri.parse("https://www.strava.com/oauth/mobile/authorize").buildUpon()
            .appendQueryParameter("client_id", app()?.first)
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("approval_prompt", "auto")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("state", loginState)
            .build()
        _state.update { it.copy(error = null) }
        return Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    suspend fun finishLogin(callback: Uri) = guarded {
        val expected = store[LOGIN_STATE]
        store[LOGIN_STATE] = null
        if (expected == null || callback.getQueryParameter("state") != expected) throw IOException("Resposta de login inesperada; tente conectar de novo")
        if (callback.getQueryParameter("error") != null) throw IOException("O acesso não foi autorizado no Strava")
        val code = callback.getQueryParameter("code") ?: throw IOException("O Strava não devolveu o código de login")
        val scopes = callback.getQueryParameter("scope").orEmpty().split(',', ' ')
        if (scopes.none { it.startsWith("activity:read") }) throw IOException("Para listar os passeios, marque a permissão de ver atividades")
        val body = tokenRequest("grant_type" to "authorization_code", "code" to code)
        saveTokens(StravaParser.tokens(body))
        val name = StravaParser.athleteName(body)
        store[ATHLETE] = name
        _state.update { it.copy(connected = true, athlete = name) }
    }

    /** Revoga o acesso no Strava (se der) e apaga os tokens daqui. */
    suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            runCatching { request("POST", "https://www.strava.com/oauth/deauthorize", bearer = accessToken(), form = emptyMap()) }
            clearTokens()
        }
        _state.update { it.copy(connected = false, athlete = null, error = null) }
    }

    /** Atividades com GPS, as mais novas primeiro; [afterSec]/[beforeSec] limitam o período. */
    suspend fun activities(page: Int = 1, afterSec: Long? = null, beforeSec: Long? = null): List<StravaActivity>? = guarded {
        val q = buildString {
            append("?per_page=").append(PAGE_SIZE).append("&page=").append(page)
            afterSec?.let { append("&after=").append(it) }
            beforeSec?.let { append("&before=").append(it) }
        }
        StravaParser.activities(api("/athlete/activities$q")).sortedByDescending { it.startEpochMs }
    }

    /** Todos os pontos da atividade. Lança IOException com mensagem para a tela. */
    suspend fun samples(activity: StravaActivity): List<ActivitySample> = withContext(Dispatchers.IO) {
        val keys = "time,latlng,distance,altitude,heartrate,cadence,watts,temp"
        val s = StravaParser.samples(api("/activities/${activity.id}/streams?keys=$keys&key_by_type=true"), activity.startEpochMs)
        if (s.isEmpty()) throw IOException("O Strava não devolveu pontos desta atividade")
        s
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? {
        _state.update { it.copy(busy = true, error = null) }
        return try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            null
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun api(path: String): String = request("GET", API + path, bearer = accessToken())

    private suspend fun accessToken(): String = refreshLock.withLock {
        val access = store[ACCESS]
        val expires = store[EXPIRES]?.toLongOrNull() ?: 0L
        if (access != null && System.currentTimeMillis() / 1000 < expires - EXPIRY_SKEW_SEC) return@withLock access
        val refresh = store[REFRESH] ?: throw IOException("Conecte-se ao Strava")
        try {
            StravaParser.tokens(tokenRequest("grant_type" to "refresh_token", "refresh_token" to refresh)).also(::saveTokens).access
        } catch (e: HttpException) {
            if (e.code == 400 || e.code == 401) {
                clearTokens()
                _state.update { it.copy(connected = false, athlete = null) }
                throw IOException("O acesso ao Strava expirou ou foi revogado; conecte de novo")
            }
            throw e
        }
    }

    private fun tokenRequest(vararg params: Pair<String, String>): String {
        val (id, secret) = app() ?: throw IOException("Falta o Client ID/Secret do Strava")
        return request("POST", "$API/oauth/token", form = mapOf("client_id" to id, "client_secret" to secret) + params)
    }

    /** Client ID e Secret em uso. */
    private fun app(): Pair<String, String>? = ownApp() ?: builtInApp()

    private fun ownApp(): Pair<String, String>? {
        return (store[CLIENT_ID] ?: return null) to (store[CLIENT_SECRET] ?: return null)
    }

    private fun builtInApp(): Pair<String, String>? =
        (BuildConfig.STRAVA_CLIENT_ID to BuildConfig.STRAVA_CLIENT_SECRET).takeIf { it.first.isNotEmpty() && it.second.isNotEmpty() }

    private fun saveTokens(t: StravaTokens) {
        store[ACCESS] = t.access
        store[REFRESH] = t.refresh
        store[EXPIRES] = t.expiresAtSec.toString()
    }

    private fun clearTokens() {
        listOf(ACCESS, REFRESH, EXPIRES, ATHLETE).forEach { store[it] = null }
    }

    private class HttpException(val code: Int, message: String) : IOException(message)

    private fun request(method: String, url: String, bearer: String? = null, form: Map<String, String>? = null): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            bearer?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            if (form != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                val body = form.entries.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw HttpException(code, errorMessage(code))
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(code: Int) = when (code) {
        400, 401 -> "O Strava recusou o acesso ($code); confira o Client ID/Secret e conecte de novo"
        402, 403 -> "O Strava negou o acesso ($code); a API exige assinatura ativa do Strava e a permissão de ver atividades"
        404 -> "Atividade não encontrada no Strava"
        429 -> "Limite de uso da API do Strava atingido; tente de novo em 15 minutos"
        else -> "Erro do Strava ($code)"
    }

    companion object {
        const val PAGE_SIZE = 30

        /** Em 2027 o Strava muda o endereço da API; os tokens já vão só no cabeçalho, como será exigido. */
        private const val API = "https://www.strava.com/api/v3"
        private const val REDIRECT = "bikecamoverlay://localhost/strava"
        private const val SCOPE = "read,activity:read_all"
        private const val EXPIRY_SKEW_SEC = 120L
        private const val CLIENT_ID = "client_id"
        private const val CLIENT_SECRET = "client_secret"
        private const val ACCESS = "access"
        private const val REFRESH = "refresh"
        private const val EXPIRES = "expires"
        private const val ATHLETE = "athlete"
        private const val LOGIN_STATE = "login_state"
    }
}
