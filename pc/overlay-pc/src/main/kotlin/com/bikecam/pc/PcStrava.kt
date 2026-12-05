package com.bikecam.pc

import com.bikecam.importer.ActivitySample
import com.bikecam.strava.StravaActivity
import com.bikecam.strava.StravaParser
import com.bikecam.strava.StravaTokens
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.UUID

/**
 * Acesso ao Strava (OAuth 2, só leitura) para a página do PC. O Client ID/Secret é de um app de API do
 * próprio usuário: digitado na página (tem preferência) ou nas variáveis STRAVA_CLIENT_ID e
 * STRAVA_CLIENT_SECRET. Ele e os tokens ficam em `dados/strava.json`, legível só pelo dono; as
 * atividades e os pontos ficam só na memória, porque as regras da API limitam guardar os dados.
 */
class PcStrava(
    dataDir: File,
    private val env: Pair<String?, String?> = System.getenv("STRAVA_CLIENT_ID") to System.getenv("STRAVA_CLIENT_SECRET"),
    /** Endereço do Strava; os testes apontam para um servidor local. */
    private val site: String = "https://www.strava.com",
) {
    private val apiBase = "$site/api/v3"
    private val file = File(dataDir, "strava.json")
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()
    private var saved: JSONObject = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
    private var loginState: String? = null

    /** Atividades da última lista, para achar a hora de início quando a página escolhe uma. */
    private val listed = HashMap<Long, StravaActivity>()

    data class Status(val configured: Boolean, val ownApp: Boolean, val connected: Boolean, val athlete: String?)

    @Synchronized
    fun status() = Status(app() != null, ownApp() != null, saved.has(REFRESH), saved.optString(ATHLETE).ifBlank { null })

    @Synchronized
    fun saveApp(clientId: String, clientSecret: String) {
        val id = clientId.trim()
        val secret = clientSecret.trim()
        require(id.matches(Regex("\\d+")) && secret.matches(Regex("[0-9a-fA-F]{20,}"))) {
            "Confira: o Client ID é só números e o Client Secret é um código longo de letras e números"
        }
        // Outro app: os tokens do anterior não valem para ele.
        if (ownApp()?.first != id) clearTokens()
        saved.put(CLIENT_ID, id).put(CLIENT_SECRET, secret)
        persist()
    }

    /** Desconecta e apaga o Client ID/Secret digitado (volta ao das variáveis, se houver). */
    fun forgetApp() {
        disconnect()
        synchronized(this) {
            saved.remove(CLIENT_ID)
            saved.remove(CLIENT_SECRET)
            persist()
        }
    }

    /**
     * Endereço de login no Strava. [redirect] é o endereço desta página (`http://localhost:8080/strava/callback`);
     * o Strava aceita localhost e 127.0.0.1 sem configurar nada no app de API.
     */
    @Synchronized
    fun loginUrl(redirect: String): String {
        val (id, _) = app() ?: throw IllegalArgumentException("Falta o Client ID/Secret do Strava")
        val state = UUID.randomUUID().toString()
        loginState = state
        return "$site/oauth/authorize?" + form(
            "client_id" to id, "redirect_uri" to redirect, "response_type" to "code",
            "approval_prompt" to "auto", "scope" to SCOPE, "state" to state,
        )
    }

    /** Resposta do login (parâmetros da volta para `/strava/callback`). Lança IOException com mensagem para a página. */
    fun finishLogin(params: Map<String, String>) {
        val expected = synchronized(this) { loginState.also { loginState = null } }
        if (expected == null || params["state"] != expected) throw IOException("Resposta de login inesperada; tente conectar de novo")
        if (params["error"] != null) throw IOException("O acesso não foi autorizado no Strava")
        val code = params["code"] ?: throw IOException("O Strava não devolveu o código de login")
        val scopes = params["scope"].orEmpty().split(',', ' ')
        if (scopes.none { it.startsWith("activity:read") }) throw IOException("Para listar os passeios, marque a permissão de ver atividades")
        val body = tokenRequest("grant_type" to "authorization_code", "code" to code)
        synchronized(this) {
            saveTokens(StravaParser.tokens(body))
            StravaParser.athleteName(body)?.let { saved.put(ATHLETE, it) } ?: saved.remove(ATHLETE)
            persist()
        }
    }

    /** Revoga o acesso no Strava (se der) e apaga os tokens daqui. */
    fun disconnect() {
        if (synchronized(this) { saved.has(REFRESH) }) {
            runCatching { request(post("$site/oauth/deauthorize", emptyMap(), accessToken())) }
        }
        synchronized(this) {
            clearTokens()
            listed.clear()
            persist()
        }
    }

    /** Atividades com GPS, as mais novas primeiro; [afterSec]/[beforeSec] limitam o período. */
    fun activities(page: Int, afterSec: Long?, beforeSec: Long?): List<StravaActivity> {
        val q = buildString {
            append("?per_page=").append(PAGE_SIZE).append("&page=").append(page.coerceAtLeast(1))
            afterSec?.let { append("&after=").append(it) }
            beforeSec?.let { append("&before=").append(it) }
        }
        val list = StravaParser.activities(api("/athlete/activities$q")).sortedByDescending { it.startEpochMs }
        synchronized(this) { list.forEach { listed[it.id] = it } }
        return list
    }

    /** Nome e pontos da atividade [id] (de uma lista anterior). */
    fun samples(id: Long): Pair<StravaActivity, List<ActivitySample>> {
        val a = synchronized(this) { listed[id] } ?: throw IllegalArgumentException("Atividade fora da lista; atualize a lista do Strava")
        val keys = "time,latlng,distance,altitude,heartrate,cadence,watts,temp"
        val s = StravaParser.samples(api("/activities/$id/streams?keys=$keys&key_by_type=true"), a.startEpochMs)
        if (s.isEmpty()) throw IOException("O Strava não devolveu pontos desta atividade")
        return a to s
    }

    // ---------------- Tokens ----------------

    private fun api(path: String): String = request(
        HttpRequest.newBuilder(URI.create(apiBase + path)).timeout(TIMEOUT)
            .header("Authorization", "Bearer ${accessToken()}").GET().build(),
    )

    @Synchronized
    private fun accessToken(): String {
        val access = saved.optString(ACCESS)
        if (access.isNotEmpty() && System.currentTimeMillis() / 1000 < saved.optLong(EXPIRES) - EXPIRY_SKEW_SEC) return access
        val refresh = saved.optString(REFRESH).ifEmpty { throw IOException("Conecte-se ao Strava") }
        try {
            return StravaParser.tokens(tokenRequest("grant_type" to "refresh_token", "refresh_token" to refresh)).also {
                saveTokens(it)
                persist()
            }.access
        } catch (e: HttpError) {
            if (e.code == 400 || e.code == 401) {
                clearTokens()
                persist()
                throw IOException("O acesso ao Strava expirou ou foi revogado; conecte de novo")
            }
            throw e
        }
    }

    private fun tokenRequest(vararg params: Pair<String, String>): String {
        val (id, secret) = synchronized(this) { app() } ?: throw IOException("Falta o Client ID/Secret do Strava")
        return request(post("$apiBase/oauth/token", mapOf("client_id" to id, "client_secret" to secret) + params))
    }

    private fun app(): Pair<String, String>? = ownApp() ?: envApp()

    private fun ownApp(): Pair<String, String>? =
        (saved.optString(CLIENT_ID) to saved.optString(CLIENT_SECRET)).takeIf { it.first.isNotEmpty() && it.second.isNotEmpty() }

    private fun envApp(): Pair<String, String>? =
        env.takeIf { !it.first.isNullOrBlank() && !it.second.isNullOrBlank() }?.let { it.first!!.trim() to it.second!!.trim() }

    private fun saveTokens(t: StravaTokens) {
        saved.put(ACCESS, t.access).put(REFRESH, t.refresh).put(EXPIRES, t.expiresAtSec)
    }

    private fun clearTokens() {
        listOf(ACCESS, REFRESH, EXPIRES, ATHLETE).forEach { saved.remove(it) }
    }

    /** Grava só o Client ID/Secret e os tokens, com permissão só do dono (onde o sistema permite). */
    private fun persist() {
        if (saved.isEmpty) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".strava.json.tmp")
        tmp.delete()
        runCatching {
            Files.createFile(tmp.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        }.onFailure { tmp.createNewFile() }
        tmp.writeText(saved.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    // ---------------- HTTP ----------------

    private class HttpError(val code: Int, message: String) : IOException(message)

    private fun post(url: String, params: Map<String, String>, bearer: String? = null): HttpRequest =
        HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .apply { bearer?.let { header("Authorization", "Bearer $it") } }
            .POST(HttpRequest.BodyPublishers.ofString(form(*params.toList().toTypedArray())))
            .build()

    private fun request(req: HttpRequest): String {
        val res = try {
            http.send(req, HttpResponse.BodyHandlers.ofString())
        } catch (e: IOException) {
            throw IOException("Sem conexão com o Strava (${e.message ?: e.javaClass.simpleName})")
        }
        if (res.statusCode() !in 200..299) throw HttpError(res.statusCode(), errorMessage(res.statusCode()))
        return res.body()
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
        private const val SCOPE = "read,activity:read_all"
        private const val EXPIRY_SKEW_SEC = 120L
        private val TIMEOUT = Duration.ofSeconds(30)
        private const val CLIENT_ID = "clientId"
        private const val CLIENT_SECRET = "clientSecret"
        private const val ACCESS = "access"
        private const val REFRESH = "refresh"
        private const val EXPIRES = "expiresAt"
        private const val ATHLETE = "athlete"

        fun form(vararg params: Pair<String, String>) =
            params.joinToString("&") { (k, v) -> URLEncoder.encode(k, Charsets.UTF_8) + "=" + URLEncoder.encode(v, Charsets.UTF_8) }
    }
}
