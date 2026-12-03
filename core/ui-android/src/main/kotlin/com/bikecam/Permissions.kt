package com.bikecam

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Consulta de permissões em tempo de execução (cada app declara as que pede na abertura). */
object Permissions {
    fun has(ctx: Context, perm: String) =
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    fun camera(ctx: Context) = has(ctx, Manifest.permission.CAMERA)
    fun location(ctx: Context) = has(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
    fun audio(ctx: Context) = has(ctx, Manifest.permission.RECORD_AUDIO)

    fun bluetooth(ctx: Context) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        has(ctx, Manifest.permission.BLUETOOTH_SCAN) && has(ctx, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        location(ctx)
    }
}
