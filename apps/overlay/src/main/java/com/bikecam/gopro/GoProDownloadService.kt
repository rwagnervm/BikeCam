package com.bikecam.gopro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bikecam.MainActivity
import com.bikecam.OverlayApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Mantém o download da GoPro vivo com o app fora da tela. O trabalho em si é do [GoProLibrary]. */
class GoProDownloadService : Service() {
    private val library by lazy { (application as OverlayApp).graph.library }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            library.cancelDownloads()
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        goForeground(notification("Preparando…", null))
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BikeCam:gopro-download").apply { acquire(3 * 60 * 60 * 1000L) }
        }
        if (job == null) {
            job = scope.launch {
                library.state.map { s -> s.downloading to s.download }.distinctUntilChanged().collect { (running, d) ->
                    if (!running) {
                        finish()
                    } else if (d != null) {
                        val pct = (d.fraction * 100).toInt()
                        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification("${d.name} $pct%", pct))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: o tipo dataSync tem limite diário; sem parar aqui o sistema derruba o app. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        library.cancelDownloads()
        finish()
    }

    private fun finish() {
        job?.cancel()
        job = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun goForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun notification(text: String, percent: Int?): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, GoProDownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Baixando da GoPro")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent ?: 0, percent == null)
            .setContentIntent(open)
            .addAction(0, "Cancelar", cancel)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Download da GoPro", NotificationManager.IMPORTANCE_LOW),
        )
    }

    companion object {
        private const val CHANNEL_ID = "gopro_download"
        private const val NOTIF_ID = 4
        private const val ACTION_CANCEL = "com.bikecam.gopro.CANCEL_DOWNLOAD"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, GoProDownloadService::class.java))
        }
    }
}
