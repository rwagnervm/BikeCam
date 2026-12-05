package com.bikecam.gopro

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.bikecam.telemetry.ble.LinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import no.nordicsemi.android.ble.observer.ConnectionObserver
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

data class GoProCandidate(val address: String, val name: String, val rssi: Int)

data class GoProState(
    val device: GoProDevice? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    val batteryPercent: Int? = null,
    val busy: Boolean = false,
    val encoding: Boolean = false,
    /** System.currentTimeMillis() da última mudança de [encoding] avisada pela câmera. */
    val encodingChangedAtMs: Long = 0L,
    /** Segundos do vídeo em gravação, segundo a câmera. */
    val videoSeconds: Int? = null,
    /** System.currentTimeMillis() em que [videoSeconds] chegou. */
    val videoSecondsAtMs: Long = 0L,
    val sdCard: SdCardStatus? = null,
    /** Segundos de vídeo que ainda cabem no cartão. */
    val remainingVideoSeconds: Long? = null,
    val sdRemainingKb: Long? = null,
    val overheating: Boolean = false,
    val cold: Boolean = false,
) {
    val ready get() = link == LinkState.CONNECTED

    /** Segundos gravados em [nowMs], andando entre um aviso da câmera e outro; null fora da gravação. */
    fun recordingSeconds(nowMs: Long = System.currentTimeMillis()): Long? =
        GoProFormat.recordingSeconds(ready && encoding, videoSeconds, videoSecondsAtMs, encodingChangedAtMs, nowMs)
}

/**
 * Controla uma GoPro (HERO9 ou mais nova) pelo Bluetooth LE com a API oficial Open GoPro:
 * acerta o relógio da câmera com o do celular ao conectar, mantém a câmera acordada (keep alive),
 * acompanha bateria/gravação e liga/desliga a gravação. Reconecta sozinha com backoff.
 */
@SuppressLint("MissingPermission") // o chamador garante BLUETOOTH_CONNECT/SCAN (ou localização em <= Android 11)
class GoProController(private val context: Context, private val scope: CoroutineScope) {

    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _state = MutableStateFlow(GoProState())
    val state: StateFlow<GoProState> = _state.asStateFlow()

    private val _scanResults = MutableStateFlow<List<GoProCandidate>>(emptyList())
    val scanResults: StateFlow<List<GoProCandidate>> = _scanResults.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val pending = ConcurrentHashMap<Int, CompletableDeferred<GoProProtocol.CommandResponse>>()

    private var gatt: GoProGattManager? = null
    private var wanted: GoProDevice? = null
    private var backoffMs = INITIAL_BACKOFF_MS
    private var reconnectJob: Job? = null
    private var keepAliveJob: Job? = null
    private var clockJob: Job? = null

    // ---------------- Scan ----------------

    private var scanJob: Job? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name ?: result.device.address
            val cand = GoProCandidate(result.device.address, name, result.rssi)
            _scanResults.update { list -> (list.filterNot { it.address == cand.address } + cand).sortedByDescending { it.rssi } }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan falhou: $errorCode")
            _scanning.value = false
        }
    }

    fun startScan(durationMs: Long = 20_000L) {
        val scanner = adapter?.bluetoothLeScanner ?: return
        stopScan()
        _scanResults.value = emptyList()
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(GoProProtocol.ADVERTISED_SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, scanCallback)
            _scanning.value = true
            scanJob = scope.launch { delay(durationMs); stopScan() }
        } catch (e: SecurityException) {
            Log.w(TAG, "sem permissão de scan", e)
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (_scanning.value) {
            try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        }
        _scanning.value = false
    }

    // ---------------- Conexão ----------------

    private var shutdownPending = false

    /** Enquanto true (download em andamento), [shutdown] fica adiado: a câmera dormiria sem o keep alive. */
    var keepConnected = false
        set(value) {
            field = value
            if (!value && shutdownPending) shutdown()
        }

    /** Conecta à câmera (ou desconecta, com null). Chamar de novo com a mesma câmera não faz nada. */
    fun use(device: GoProDevice?) {
        if (device != null) shutdownPending = false
        if (device == wanted) return
        release()
        wanted = device
        _state.value = GoProState(device = device)
        if (device != null) connect()
    }

    /** Desconectada e esperando a próxima tentativa: tenta já (o usuário tocou em "Conectar"). */
    fun retryNow() {
        if (wanted == null || state.value.link == LinkState.CONNECTED || state.value.link == LinkState.CONNECTING) return
        reconnectJob?.cancel()
        backoffMs = INITIAL_BACKOFF_MS
        setLink(LinkState.CONNECTING)
        connect()
    }

    private fun connect() {
        val target = wanted ?: return
        val device: BluetoothDevice = try { adapter?.getRemoteDevice(target.address) } catch (_: IllegalArgumentException) { null } ?: return
        val g = gatt ?: newManager().also { gatt = it }
        g.connect(device)
            .useAutoConnect(false)
            .retry(2, 300)
            .timeout(20_000)
            .fail { _, status -> Log.d(TAG, "falha ao conectar ($status)") }
            .enqueue()
    }

    /** Cada gerenciador só mexe no estado enquanto for o atual (eventos atrasados de um antigo são ignorados). */
    private fun newManager(): GoProGattManager {
        lateinit var m: GoProGattManager
        m = GoProGattManager(context, ::onCommandResponse, ::onQueryResponse)
        m.setConnectionObserver(object : ConnectionObserver {
            override fun onDeviceConnecting(device: BluetoothDevice) {
                if (gatt === m && _state.value.link != LinkState.RECONNECTING) setLink(LinkState.CONNECTING)
            }
            override fun onDeviceConnected(device: BluetoothDevice) {}
            override fun onDeviceReady(device: BluetoothDevice) { if (gatt === m) onReady() }
            override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) { if (gatt === m) scheduleReconnect() }
            override fun onDeviceDisconnecting(device: BluetoothDevice) {}
            override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) { if (gatt === m) scheduleReconnect() }
        })
        return m
    }

    private fun onReady() {
        backoffMs = INITIAL_BACKOFF_MS
        setLink(LinkState.CONNECTED)
        val g = gatt ?: return
        g.sendQuery(GoProProtocol.registerStatuses())
        clockJob?.cancel()
        clockJob = scope.launch {
            val at = GoProProtocol.clockSyncAt(System.currentTimeMillis())
            delay(at - System.currentTimeMillis())
            if (gatt === g) g.sendCommand(GoProProtocol.setDateTime(Calendar.getInstance().apply { timeInMillis = at }))
        }
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                g.sendSetting(GoProProtocol.keepAlive())
                delay(KEEP_ALIVE_MS)
            }
        }
    }

    private fun setLink(link: LinkState) = _state.update { it.copy(link = link) }

    private fun scheduleReconnect() {
        keepAliveJob?.cancel()
        clockJob?.cancel()
        pending.values.forEach { it.complete(GoProProtocol.CommandResponse(-1, -1)) }
        pending.clear()
        if (wanted == null) { setLink(LinkState.DISCONNECTED); return }
        setLink(LinkState.RECONNECTING)
        reconnectJob?.cancel()
        val wait = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        reconnectJob = scope.launch {
            delay(wait)
            connect()
        }
    }

    private fun onCommandResponse(msg: ByteArray) {
        val r = GoProProtocol.parseCommandResponse(msg) ?: return
        pending.remove(r.id)?.complete(r)
    }

    private fun onQueryResponse(msg: ByteArray) {
        val m = GoProProtocol.parseStatusMessage(msg) ?: return
        if (m.queryId !in STATUS_QUERIES || m.result != 0) return
        val v = m.values
        val now = System.currentTimeMillis()
        _state.update { s ->
            val encoding = v[GoProProtocol.STATUS_ENCODING]?.let { it != 0L } ?: s.encoding
            val progress = v[GoProProtocol.STATUS_VIDEO_PROGRESS]?.toInt()
            s.copy(
                batteryPercent = v[GoProProtocol.STATUS_BATTERY_PERCENT]?.toInt() ?: s.batteryPercent,
                busy = v[GoProProtocol.STATUS_BUSY]?.let { it != 0L } ?: s.busy,
                encoding = encoding,
                encodingChangedAtMs = if (encoding != s.encoding) now else s.encodingChangedAtMs,
                videoSeconds = progress ?: s.videoSeconds,
                videoSecondsAtMs = if (progress != null) now else s.videoSecondsAtMs,
                sdCard = v[GoProProtocol.STATUS_PRIMARY_STORAGE]?.let(SdCardStatus::fromStatus) ?: s.sdCard,
                remainingVideoSeconds = v[GoProProtocol.STATUS_REMAINING_VIDEO_SECONDS] ?: s.remainingVideoSeconds,
                sdRemainingKb = v[GoProProtocol.STATUS_SD_REMAINING_KB] ?: s.sdRemainingKb,
                overheating = v[GoProProtocol.STATUS_OVERHEATING]?.let { it != 0L } ?: s.overheating,
                cold = v[GoProProtocol.STATUS_COLD]?.let { it != 0L } ?: s.cold,
            )
        }
    }

    /** Liga/desliga a gravação. Devolve true se a câmera aceitou o comando. */
    suspend fun setRecording(on: Boolean): Boolean = command(GoProProtocol.CMD_SHUTTER, GoProProtocol.shutter(on))

    /** Liga/desliga o Wi-Fi da câmera (liveview e lista de vídeos; ver [GoProWifi]). */
    suspend fun setWifiAp(on: Boolean): Boolean = command(GoProProtocol.CMD_AP_CONTROL, GoProProtocol.apControl(on))

    /** Nome e senha da rede Wi-Fi da câmera, lidos pelo Bluetooth. */
    suspend fun wifiCredentials(): Pair<String, String>? {
        val g = gatt ?: return null
        if (!_state.value.ready) return null
        val d = CompletableDeferred<Pair<String, String>?>()
        g.readWifiCredentials { d.complete(it) }
        return withTimeoutOrNull(COMMAND_TIMEOUT_MS) { d.await() }
    }

    /** Marca um HiLight no vídeo em gravação. */
    suspend fun hilight(): Boolean = command(GoProProtocol.CMD_HILIGHT, GoProProtocol.hilight())

    private suspend fun command(id: Int, bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        if (!_state.value.ready) return false
        val d = CompletableDeferred<GoProProtocol.CommandResponse>()
        pending.put(id, d)?.complete(GoProProtocol.CommandResponse(id, -1))
        g.sendCommand(bytes) { d.complete(GoProProtocol.CommandResponse(id, -1)) }
        val r = withTimeoutOrNull(COMMAND_TIMEOUT_MS) { d.await() }
        pending.remove(id, d)
        return r?.ok == true
    }

    private fun release() {
        reconnectJob?.cancel()
        keepAliveJob?.cancel()
        clockJob?.cancel()
        pending.clear()
        gatt?.let { g ->
            g.disconnect().enqueue()
            g.close()
        }
        gatt = null
        backoffMs = INITIAL_BACKOFF_MS
    }

    /** Desconecta e esquece a câmera atual (o bond no Android continua). */
    fun shutdown() {
        stopScan()
        shutdownPending = keepConnected
        if (!keepConnected) use(null)
    }

    private companion object {
        const val TAG = "BikeCam.GoPro"
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 15_000L
        const val KEEP_ALIVE_MS = 3_000L
        const val COMMAND_TIMEOUT_MS = 5_000L
        val STATUS_QUERIES = setOf(
            GoProProtocol.QUERY_GET_STATUS,
            GoProProtocol.QUERY_REGISTER_STATUS,
            GoProProtocol.QUERY_STATUS_PUSH,
        )
    }
}
