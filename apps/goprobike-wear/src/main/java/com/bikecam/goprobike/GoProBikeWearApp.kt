package com.bikecam.goprobike

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.bikecam.gopro.GoProState
import com.bikecam.gopro.remote.GoProRemote
import com.bikecam.gopro.remote.GoProRemoteHost
import com.bikecam.gopro.remote.GoProRemoteService
import com.bikecam.gopro.remote.R as RemoteR

class GoProBikeWearApp : Application(), GoProRemoteHost {
    override lateinit var remote: GoProRemote
        private set

    override fun onCreate() {
        super.onCreate()
        remote = GoProRemote(this)
    }

    /**
     * Ongoing Activity: o ícone na face do relógio e na lista de recentes, com o cronômetro da
     * gravação, que volta ao app com um toque.
     */
    override fun decorateNotification(context: Context, builder: NotificationCompat.Builder, state: GoProState) {
        val recording = state.recordingSeconds()
        val status = Status.Builder().apply {
            if (recording != null) {
                addTemplate("#t#")
                addPart("t", Status.StopwatchPart(SystemClock.elapsedRealtime() - recording * 1000))
            } else {
                addTemplate(if (state.ready) "GoPro" else "…")
            }
        }.build()
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, WearActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        OngoingActivity.Builder(context, GoProRemoteService.NOTIFICATION_ID, builder)
            .setStaticIcon(RemoteR.drawable.ic_gopro_notification)
            .setTouchIntent(open)
            .setStatus(status)
            .build()
            .apply(context)
    }
}
