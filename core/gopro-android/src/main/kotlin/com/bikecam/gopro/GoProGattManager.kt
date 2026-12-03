package com.bikecam.gopro

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import android.util.Log
import no.nordicsemi.android.ble.BleManager

/**
 * Conexão GATT com a GoPro (Nordic Android BLE Library). Faz o bonding na primeira vez (a câmera
 * precisa estar em modo de pareamento), liga as notificações das três características de resposta
 * e repassa cada mensagem já remontada.
 */
internal class GoProGattManager(
    context: Context,
    private val onCommandResponse: (ByteArray) -> Unit,
    private val onQueryResponse: (ByteArray) -> Unit,
) : BleManager(context) {

    private var command: BluetoothGattCharacteristic? = null
    private var commandResponse: BluetoothGattCharacteristic? = null
    private var settings: BluetoothGattCharacteristic? = null
    private var settingsResponse: BluetoothGattCharacteristic? = null
    private var query: BluetoothGattCharacteristic? = null
    private var queryResponse: BluetoothGattCharacteristic? = null

    private var wifiSsid: BluetoothGattCharacteristic? = null
    private var wifiPassword: BluetoothGattCharacteristic? = null

    private val commandAssembler = GoProProtocol.Assembler()
    private val queryAssembler = GoProProtocol.Assembler()

    override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
        val s = gatt.getService(GoProProtocol.CONTROL_SERVICE) ?: return false
        command = s.getCharacteristic(GoProProtocol.COMMAND)
        commandResponse = s.getCharacteristic(GoProProtocol.COMMAND_RESPONSE)
        settings = s.getCharacteristic(GoProProtocol.SETTINGS)
        settingsResponse = s.getCharacteristic(GoProProtocol.SETTINGS_RESPONSE)
        query = s.getCharacteristic(GoProProtocol.QUERY)
        queryResponse = s.getCharacteristic(GoProProtocol.QUERY_RESPONSE)
        gatt.getService(GoProProtocol.WIFI_AP_SERVICE)?.let { ap ->
            wifiSsid = ap.getCharacteristic(GoProProtocol.WIFI_AP_SSID)
            wifiPassword = ap.getCharacteristic(GoProProtocol.WIFI_AP_PASSWORD)
        }
        return command != null && commandResponse != null && settings != null && query != null && queryResponse != null
    }

    @Suppress("DEPRECATION") // createBond() não refaz um bond existente (ensureBond() refaria)
    override fun initialize() {
        if (!isBonded) createBond().enqueue()
        setNotificationCallback(commandResponse).with { _, data ->
            data.value?.let(commandAssembler::accept)?.let(onCommandResponse)
        }
        setNotificationCallback(queryResponse).with { _, data ->
            data.value?.let(queryAssembler::accept)?.let(onQueryResponse)
        }
        enableNotifications(commandResponse).enqueue()
        settingsResponse?.let { enableNotifications(it).enqueue() }
        enableNotifications(queryResponse).enqueue()
    }

    override fun onServicesInvalidated() {
        command = null
        commandResponse = null
        settings = null
        settingsResponse = null
        query = null
        queryResponse = null
        wifiSsid = null
        wifiPassword = null
    }

    /** Lê o nome e a senha da rede Wi-Fi da câmera; [onResult] recebe null se não conseguir. */
    fun readWifiCredentials(onResult: (Pair<String, String>?) -> Unit) {
        val ssidChar = wifiSsid
        val passChar = wifiPassword
        if (ssidChar == null || passChar == null || !isReady) { onResult(null); return }
        var ssid: String? = null
        readCharacteristic(ssidChar)
            .with { _, data -> ssid = data.value?.toString(Charsets.UTF_8) }
            .fail { _, _ -> onResult(null) }
            .enqueue()
        readCharacteristic(passChar)
            .with { _, data ->
                val s = ssid
                val p = data.value?.toString(Charsets.UTF_8)
                onResult(if (s.isNullOrEmpty() || p == null) null else s to p)
            }
            .fail { _, _ -> onResult(null) }
            .enqueue()
    }

    fun sendCommand(bytes: ByteArray, onFail: () -> Unit = {}) = write(command, bytes, onFail)
    fun sendSetting(bytes: ByteArray) = write(settings, bytes) {}
    fun sendQuery(bytes: ByteArray) = write(query, bytes) {}

    private fun write(c: BluetoothGattCharacteristic?, bytes: ByteArray, onFail: () -> Unit) {
        if (c == null || !isReady) { onFail(); return }
        writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            .fail { _, status -> Log.w(TAG, "escrita falhou ($status)"); onFail() }
            .enqueue()
    }

    override fun getMinLogPriority(): Int = Log.WARN

    override fun log(priority: Int, message: String) {
        Log.println(priority, TAG, message)
    }

    private companion object {
        const val TAG = "BikeCam.GoPro"
    }
}
