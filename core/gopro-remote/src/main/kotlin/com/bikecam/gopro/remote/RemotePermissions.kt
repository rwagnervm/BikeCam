package com.bikecam.gopro.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Permissões que o GoProBike pede ao abrir: Bluetooth (ou localização até o Android 11) e notificações. */
object RemotePermissions {
    fun required(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION) // procurar aparelhos Bluetooth até o Android 11
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    fun missing(ctx: Context): Array<String> =
        required().filterNot { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }.toTypedArray()

    /** Sem estas, não dá para procurar nem conectar a câmera. */
    fun bluetoothGranted(ctx: Context): Boolean = required()
        .filter { it != Manifest.permission.POST_NOTIFICATIONS }
        .all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
}
