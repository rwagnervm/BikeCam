package com.bikecam.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat

/** O que chega de outros apps: trilhas compartilhadas e a volta do login do Strava. */
class IncomingIntents {
    var track by mutableStateOf<Uri?>(null)
    var stravaCallback by mutableStateOf<Uri?>(null)

    fun handle(intent: Intent) {
        // Reaberto pelos apps recentes, o Android repete o intent antigo.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (intent.action) {
            Intent.ACTION_SEND -> track = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> intent.data?.takeIf { it.scheme == "bikecamoverlay" }?.let { stravaCallback = it }
        }
    }
}
