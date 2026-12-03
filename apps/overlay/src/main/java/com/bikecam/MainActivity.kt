package com.bikecam

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.bikecam.ui.OverlayRoot

class MainActivity : ComponentActivity() {

    private val graph by lazy { (application as OverlayApp).graph }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) graph.incoming.handle(intent)
        setContent { OverlayRoot(graph) }

        val missing = Permissions.required().filterNot { Permissions.has(this, it) }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        graph.incoming.handle(intent)
    }
}
