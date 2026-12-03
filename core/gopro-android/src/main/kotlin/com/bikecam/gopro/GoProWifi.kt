package com.bikecam.gopro

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Rede Wi-Fi da GoPro: liga o ponto de acesso dela pelo Bluetooth, lê nome e senha e conecta o celular
 * só para este app (WifiNetworkSpecifier, Android 10+; a internet continua pelos dados móveis). Um dono
 * por vez: a prévia ao vivo ou a lista de vídeos. Use na thread principal.
 */
class GoProWifi(private val context: Context, private val goPro: GoProController, private val scope: CoroutineScope) {
    enum class Owner(val label: String) { LIVE_VIEW("a prévia ao vivo"), LIBRARY("a lista de vídeos") }

    private val cm get() = context.getSystemService(ConnectivityManager::class.java)
    private var owner: Owner? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * Conecta e devolve a rede. Lança IOException com a mensagem para a tela. Em qualquer caso (inclusive
     * falha) chame [release] depois. [onLost] avisa se a rede cair.
     */
    suspend fun acquire(who: Owner, onStep: (String) -> Unit, onLost: () -> Unit): Network {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IOException("Precisa do Android 10 ou mais novo")
        owner?.let { if (it != who) throw IOException("O Wi-Fi da GoPro está em uso por ${it.label}") }
        owner = who
        onStep("ligando o Wi-Fi da GoPro…")
        if (!goPro.setWifiAp(true)) throw IOException("A GoPro não ligou o Wi-Fi")
        val creds = goPro.wifiCredentials() ?: throw IOException("Não foi possível ler a rede Wi-Fi da GoPro")
        onStep("conectando à rede ${creds.first}…")
        return join(creds.first, creds.second, onLost) ?: throw IOException("O celular não conectou ao Wi-Fi da GoPro")
    }

    /** Solta a rede e desliga o Wi-Fi da câmera, para poupar a bateria dela (o BLE continua). */
    suspend fun release(who: Owner) {
        if (owner != who) return
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        if (goPro.state.value.ready) goPro.setWifiAp(false)
        if (owner == who) owner = null
    }

    /** Pede ao Android a rede da GoPro só para este app. Na 1ª vez o sistema mostra uma confirmação. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun join(ssid: String, password: String, onLost: () -> Unit): Network? {
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val result = CompletableDeferred<Network?>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { result.complete(network) }
            override fun onUnavailable() { result.complete(null) }
            override fun onLost(network: Network) {
                val self = this
                scope.launch { if (callback === self) onLost() } // a de uma conexão já solta não interessa
            }
        }
        callback = cb
        cm.requestNetwork(request, cb)
        // O Android só conecta quando uma varredura enxerga a câmera, e a periódica é lenta; o sistema
        // aceita até 4 pedidos a cada 2 minutos (os demais são ignorados).
        val scans = scope.launch {
            repeat(4) {
                delay(SCAN_EVERY_MS)
                @Suppress("DEPRECATION")
                context.getSystemService(WifiManager::class.java).startScan()
            }
        }
        return try {
            withTimeoutOrNull(WIFI_TIMEOUT_MS) { result.await() }
        } finally {
            scans.cancel()
        }
    }

    private companion object {
        const val WIFI_TIMEOUT_MS = 60_000L
        const val SCAN_EVERY_MS = 4_000L
    }
}
