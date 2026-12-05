package com.bikecam.gopro.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.bikecam.telemetry.ble.LinkState
import com.bikecam.gopro.GoProFormat
import com.bikecam.gopro.GoProState
import com.bikecam.gopro.goProStatusText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Mantém a conexão com a GoPro com a tela apagada (serviço em primeiro plano `connectedDevice`) e
 * mostra o estado numa notificação com Gravar/Parar, HiLight e Liberar. Segura a CPU acordada
 * (wake lock parcial) para o keep alive a cada 3 s e o acerto de hora saírem na hora certa.
 * Para sozinho quando o [GoProRemote] deixa de querer a conexão.
 */
class GoProRemoteService : Service() {
    private val host get() = application as GoProRemoteHost
    private val remote get() = host.remote
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (!goForeground(build(remote.state.value))) return
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BikeGoPro:conexao")
            ?.apply { acquire(MAX_WAKE_MS) }
        scope.launch {
            remote.connectWanted.collect { wanted ->
                if (!wanted) {
                    ServiceCompat.stopForeground(this@GoProRemoteService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        // Só o que muda a notificação (o status 13 chega a cada segundo durante a gravação).
        scope.launch {
            combine(remote.state, remote.saved) { s, _ -> s }
                .map { it to NotificationKey.of(it) }
                .distinctUntilChanged { a, b -> a.second == b.second }
                .collect { (s, _) -> show(build(s)) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> remote.connect()
            ACTION_TOGGLE -> remote.toggleRecording()
            ACTION_HILIGHT -> remote.hilight()
            ACTION_RELEASE -> remote.release()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    private fun goForeground(n: Notification): Boolean = try {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        true
    } catch (e: Exception) {
        // Sem a permissão de Bluetooth, ou aberto com o app em segundo plano.
        Log.w(TAG, "não deu para ficar em primeiro plano", e)
        remote.notify("Sem permissão para manter a GoPro conectada", error = true)
        remote.release()
        stopSelf()
        false
    }

    private fun show(n: Notification) {
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) {
        }
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "GoPro conectada", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Estado da GoPro e botões de gravar, HiLight e liberar"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }

    private fun build(s: GoProState): Notification {
        val name = remote.saved.value?.name ?: "GoPro"
        val recording = s.recordingSeconds()
        val text = buildString {
            append(goProStatusText(s))
            if (s.ready) s.remainingVideoSeconds?.let { append(" · resta ").append(GoProFormat.remaining(it)) }
        }
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gopro_notification)
            .setContentTitle(if (recording != null) "$name · gravando" else name)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp())
        if (recording != null) {
            b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - recording * 1000)
        } else {
            b.setShowWhen(false)
        }
        // Caiu a conexão: ela volta sozinha, mas "Conectar" tenta na hora; "Liberar" para de procurar.
        if (s.link == LinkState.RECONNECTING || s.link == LinkState.DISCONNECTED) b.addAction(0, "Conectar", action(ACTION_CONNECT))
        if (s.ready) {
            b.addAction(0, if (s.encoding) "Parar" else "Gravar", action(ACTION_TOGGLE))
            if (s.encoding) b.addAction(0, "HiLight", action(ACTION_HILIGHT))
        }
        b.addAction(0, "Liberar", action(ACTION_RELEASE))
        host.decorateNotification(this, b, s)
        return b.build()
    }

    private fun openApp(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(name: String): PendingIntent =
        PendingIntent.getService(
            this, name.hashCode(), Intent(this, GoProRemoteService::class.java).setAction(name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** O que aparece na notificação (bateria de 5 em 5 %, para não refazê-la a cada ponto). */
    private data class NotificationKey(
        val link: Any, val encoding: Boolean, val recordingStartS: Long?, val battery: Int?,
        val sd: Any?, val remainingMin: Long?, val hot: Boolean, val cold: Boolean,
    ) {
        companion object {
            fun of(s: GoProState) = NotificationKey(
                s.link, s.encoding,
                s.recordingSeconds()?.let { System.currentTimeMillis() / 1000 - it }?.let { it / 5 },
                s.batteryPercent?.let { it / 5 }, s.sdCard,
                // Durante a gravação o tempo restante cai a cada segundo: só muda a notificação de 10 em 10 min.
                s.remainingVideoSeconds?.let { it / 600 }, s.overheating, s.cold,
            )
        }
    }

    companion object {
        private const val TAG = "BikeGoPro"
        const val CHANNEL_ID = "gopro_remote"
        const val NOTIFICATION_ID = 41
        private const val ACTION_CONNECT = "com.bikecam.gopro.remote.CONNECT"
        private const val ACTION_TOGGLE = "com.bikecam.gopro.remote.TOGGLE"
        private const val ACTION_HILIGHT = "com.bikecam.gopro.remote.HILIGHT"
        private const val ACTION_RELEASE = "com.bikecam.gopro.remote.RELEASE"

        /** Limite de segurança do wake lock (um pedal longo). */
        private const val MAX_WAKE_MS = 10L * 60 * 60 * 1000
    }
}
