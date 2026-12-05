package com.bikecam.gopro.remote

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.bikecam.gopro.GoProCandidate
import com.bikecam.gopro.GoProController
import com.bikecam.gopro.GoProDevice
import com.bikecam.gopro.GoProState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Aviso curto para a tela ([atMs] = SystemClock.elapsedRealtime(), para sumir depois de alguns segundos). */
data class RemoteNotice(val text: String, val isError: Boolean, val atMs: Long = SystemClock.elapsedRealtime())

/** O Application do app implementa para o [GoProRemoteService] achar o controle. */
interface GoProRemoteHost {
    val remote: GoProRemote

    /** Acréscimos do app à notificação do serviço (no relógio: a Ongoing Activity). */
    fun decorateNotification(context: Context, builder: NotificationCompat.Builder, state: GoProState) {}
}

/**
 * Controle remoto de uma GoPro: a câmera escolhida (salva), a conexão (mantida pelo
 * [GoProRemoteService] enquanto [connectWanted]), iniciar/parar com vibração ao confirmar e HiLight.
 * Uma instância por processo, criada pelo Application.
 */
class GoProRemote(context: Context) {
    private val app = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val controller = GoProController(app, scope)
    private val haptics = Haptics(app)
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val state: StateFlow<GoProState> get() = controller.state

    private val _saved = MutableStateFlow(GoProDevice.decode(prefs.getString(KEY_DEVICE, null)))
    val saved: StateFlow<GoProDevice?> = _saved.asStateFlow()

    /** true entre [connect] e [release]: o serviço fica de pé e a conexão volta sozinha se cair. */
    private val _connectWanted = MutableStateFlow(false)
    val connectWanted: StateFlow<Boolean> = _connectWanted.asStateFlow()

    /** Comando de gravação esperando a resposta da câmera. */
    private val _commandBusy = MutableStateFlow(false)
    val commandBusy: StateFlow<Boolean> = _commandBusy.asStateFlow()

    private val _notice = MutableStateFlow<RemoteNotice?>(null)
    val notice: StateFlow<RemoteNotice?> = _notice.asStateFlow()

    /** Chamado antes de iniciar a gravação (no celular: desligar a prévia ao vivo, que impede gravar até a HERO11). */
    var beforeRecording: suspend () -> Unit = {}

    /** Salva a câmera escolhida na busca e conecta. */
    fun choose(c: GoProCandidate) {
        controller.stopScan()
        val d = GoProDevice(c.address, c.name)
        prefs.edit { putString(KEY_DEVICE, d.encode()) }
        _saved.value = d
        if (_connectWanted.value) controller.use(d) else connect()
    }

    /**
     * Conecta à câmera salva (acerta a hora ao conectar) e mantém a conexão pelo serviço. Se já
     * estava querendo a conexão e ela caiu, tenta de novo na hora, sem esperar a próxima tentativa.
     */
    fun connect() {
        val d = _saved.value ?: return
        val already = _connectWanted.value
        _connectWanted.value = true
        controller.use(d)
        if (already) controller.retryNow()
        ContextCompat.startForegroundService(app, Intent(app, GoProRemoteService::class.java))
    }

    /** Desconecta e deixa a câmera livre para outro aparelho (a GoPro aceita uma conexão por vez). */
    fun release() {
        _connectWanted.value = false
        controller.shutdown()
    }

    fun forget() {
        release()
        prefs.edit { remove(KEY_DEVICE) }
        _saved.value = null
    }

    fun startScan() = controller.startScan()

    fun stopScan() = controller.stopScan()

    /** Inicia ou para a gravação; vibra quando a câmera confirma (longo = começou, dois curtos = parou). */
    fun toggleRecording() {
        if (_commandBusy.value) return
        val s = state.value
        if (!s.ready) {
            notify("A GoPro não está conectada", error = true)
            return
        }
        val start = !s.encoding
        _commandBusy.value = true
        scope.launch {
            try {
                if (start) beforeRecording()
                val ok = controller.setRecording(start)
                if (ok) {
                    if (start) haptics.started() else haptics.stopped()
                    notify(if (start) "Gravando" else "Gravação parada", error = false)
                } else {
                    haptics.failed()
                    notify(if (start) "A GoPro não começou a gravar" else "A GoPro não parou", error = true)
                }
            } finally {
                _commandBusy.value = false
            }
        }
    }

    fun hilight() {
        if (!state.value.encoding) {
            notify("HiLight só durante a gravação", error = true)
            return
        }
        scope.launch {
            if (controller.hilight()) {
                haptics.tick()
                notify("HiLight marcado", error = false)
            } else {
                haptics.failed()
                notify("A GoPro não marcou o HiLight", error = true)
            }
        }
    }

    fun notify(text: String, error: Boolean) {
        _notice.value = RemoteNotice(text, error)
    }

    private companion object {
        const val PREFS = "gopro_remote"
        const val KEY_DEVICE = "device"
    }
}
