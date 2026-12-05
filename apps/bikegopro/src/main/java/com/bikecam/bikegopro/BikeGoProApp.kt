package com.bikecam.bikegopro

import android.app.Application
import com.bikecam.gopro.GoProLiveView
import com.bikecam.gopro.GoProWifi
import com.bikecam.gopro.remote.GoProRemote
import com.bikecam.gopro.remote.GoProRemoteHost

class BikeGoProApp : Application(), GoProRemoteHost {
    override lateinit var remote: GoProRemote
        private set
    lateinit var liveView: GoProLiveView
        private set

    override fun onCreate() {
        super.onCreate()
        remote = GoProRemote(this)
        val wifi = GoProWifi(this, remote.controller, remote.scope)
        liveView = GoProLiveView(this, wifi, remote.scope)
        // Até a HERO11 a câmera não grava com a prévia ligada.
        remote.beforeRecording = { liveView.stopAndWait() }
    }
}
