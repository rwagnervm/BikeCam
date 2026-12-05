package com.bikecam.bikegopro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.bikecam.bikegopro.ui.BikeGoProRoot
import com.bikecam.gopro.remote.RemotePermissions

class MainActivity : ComponentActivity() {
    private val app get() = application as BikeGoProApp

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (RemotePermissions.bluetoothGranted(this)) app.remote.connect()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BikeGoProRoot(app) }
        // Abrir o app é querer usar a câmera: conecta à salva (e acerta a hora dela).
        val missing = RemotePermissions.missing(this)
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing)
        } else if (savedInstanceState == null) {
            app.remote.connect()
        }
    }
}
