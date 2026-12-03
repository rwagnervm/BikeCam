package com.bikecam.telemetry.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import android.util.Log
import no.nordicsemi.android.ble.BleManager

/**
 * Conexão GATT de um único sensor (FC, CSC ou botão remoto), baseada na Nordic Android BLE Library.
 * Habilita notificações da característica de medição (ou do botão) e repassa os bytes crus.
 */
internal class SensorGattManager(
    context: Context,
    private val type: SensorType,
    private val onMeasurement: (ByteArray) -> Unit,
) : BleManager(context) {

    private var measurement: BluetoothGattCharacteristic? = null
    private var state: BluetoothGattCharacteristic? = null

    private val serviceUuid get() = when (type) {
        SensorType.HEART_RATE -> BleUuids.HEART_RATE_SERVICE
        SensorType.CSC -> BleUuids.CSC_SERVICE
        SensorType.REMOTE -> BleUuids.REMOTE_SERVICE
    }
    private val charUuid get() = when (type) {
        SensorType.HEART_RATE -> BleUuids.HEART_RATE_MEASUREMENT
        SensorType.CSC -> BleUuids.CSC_MEASUREMENT
        SensorType.REMOTE -> BleUuids.REMOTE_BUTTON
    }

    override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
        val service = gatt.getService(serviceUuid) ?: return false
        val c = service.getCharacteristic(charUuid) ?: return false
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0) return false
        measurement = c
        if (type == SensorType.REMOTE) state = service.getCharacteristic(BleUuids.REMOTE_STATE)
        return true
    }

    /** Botão remoto: avisa se está gravando (o LED do botão acompanha). Ignorado nos outros sensores. */
    fun writeRecordingState(recording: Boolean) {
        val c = state ?: return
        if (!isReady) return
        writeCharacteristic(c, byteArrayOf(if (recording) 1 else 0), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT).enqueue()
    }

    override fun initialize() {
        setNotificationCallback(measurement).with { _, data ->
            data.value?.let(onMeasurement)
        }
        enableNotifications(measurement).enqueue()
    }

    override fun onServicesInvalidated() {
        measurement = null
        state = null
    }

    override fun getMinLogPriority(): Int = Log.WARN

    override fun log(priority: Int, message: String) {
        Log.println(priority, "BikeCam.BLE", message)
    }
}
