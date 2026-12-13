package com.rafael.moto

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConnState(val label: String) {
    OFF("Monitor parado"),
    WAITING("Aguardando a moto… (ligada, perto e com o app oficial fechado)"),
    CONNECTED("Conectado, abrindo sessão…"),
    READY("Conectado"),
    PAIR_WAIT("Token recusado: DESLIGUE e LIGUE a moto para o Funride parear"),
    PAIRING("Pareando com a moto…"),
}

/**
 * Estado compartilhado entre o serviço e a tela. Tudo aqui roda na thread
 * principal (o MotoBle já entrega os eventos nela).
 */
object MotoHub {
    var conn: ConnState = ConnState.OFF
    var sessionOk: Boolean = false
    var sessionMsg: String = ""

    var status: Status? = null
    var statusAt: Long = 0L            // SystemClock.elapsedRealtime()
    var restVolts: Double? = null
    var battery: BatteryLevel = BatteryLevel.UNKNOWN

    /** Resultado do último comando, para a tela. */
    var actionMsg: String = ""

    /** Controle BLE vivo (null quando o serviço está parado). */
    var controller: MotoBle? = null

    /** Já ficou pronto ao menos uma vez nesta sessão (controla tela cheia × faixa). */
    var everReady: Boolean = false
    /** Momento em que a animação de sucesso deve tocar (só quando tudo está pronto). */
    var pairSuccessAt: Long = 0L
    /** Pareou (10 00 OK), mas ainda espera a sessão reconectar e liberar os controles. */
    var awaitingReadyAfterPair: Boolean = false
    var pairedAt: Long = 0L

    fun markReady() {
        everReady = true
        if (awaitingReadyAfterPair) {
            // só agora, com a sessão aberta, mostramos o sucesso e vamos para a moto
            awaitingReadyAfterPair = false
            pairSuccessAt = SystemClock.elapsedRealtime()
        }
    }

    /** Pareamento por token aceito. Não é sucesso ainda: espera a sessão ficar pronta. */
    fun markPaired() {
        awaitingReadyAfterPair = true
        pairedAt = SystemClock.elapsedRealtime()
        pairSuccessAt = 0L
    }

    private var pending: Action? = null
    private var pendingAt: Long = 0L
    private val h = Handler(Looper.getMainLooper())

    /** Ação enviada que ainda espera retorno da moto (a tela anima o botão enquanto isso). */
    val pendingAction: Action? get() = pending

    /** Resultado de uma ação, para a tela. */
    enum class Feedback {
        OK,     // a moto confirmou → verde
        ERROR,  // a moto respondeu erro → vermelho
        NONE,   // sem retorno (tempo esgotado / não enviou) → só volta ao normal
    }

    var feedbackSeq: Long = 0L
        private set
    var feedbackAction: Action? = null
        private set
    var feedbackResult: Feedback = Feedback.NONE
        private set

    private fun emitFeedback(a: Action?, result: Feedback) {
        feedbackAction = a
        feedbackResult = result
        feedbackSeq++
        changed()
    }

    val log = ArrayDeque<String>()
    private const val LOG_MAX = 300
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    private val listeners = LinkedHashSet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun changed() { listeners.toList().forEach { it() } }

    fun addLog(line: String) {
        android.util.Log.i("Funride", line) // aparece no bugreport (CAPTURAR_HCI.bat)
        log.addLast("${timeFmt.format(Date())}  $line")
        while (log.size > LOG_MAX) log.removeFirst()
        changed()
    }

    /** Erro: vai para o log da tela. [where] = onde aconteceu (ex.: "MotoBle.sessao"). */
    fun error(where: String, msg: String, t: Throwable? = null) {
        addLog("ERRO [$where] $msg" + (t?.let { " — $it" } ?: ""))
    }

    private val actionTimeout = Runnable {
        val a = pending ?: return@Runnable
        pending = null
        error("Acao.${a.name}", "${a.label}: sem resposta da moto")
        emitFeedback(a, Feedback.NONE) // sem resposta → volta ao normal, sem cor
    }

    /** Pedido vindo da tela. Retorna false se não deu para enviar. */
    fun requestAction(a: Action): Boolean {
        val c = controller
        if (c == null || !sessionOk) {
            error("Acao.${a.name}", "${a.label} pedido sem conexão/sessão (conn=$conn, sessão=$sessionOk)")
            emitFeedback(a, Feedback.NONE)
            return false
        }
        if (!c.sendAction(a)) {
            error("Acao.${a.name}", "${a.label}: falhou ao enviar o comando")
            emitFeedback(a, Feedback.NONE)
            return false
        }
        pending = a
        pendingAt = SystemClock.elapsedRealtime()
        h.removeCallbacks(actionTimeout)
        h.postDelayed(actionTimeout, 4_000)
        changed() // a tela começa a animar o botão já
        return true
    }

    /** Resposta 10 02 da moto. */
    fun onActionReply(ok: Boolean, raw: String) {
        val a = pending
        if (!ok) {
            error("Acao.${a?.name ?: "?"}", "A moto respondeu ERRO: $raw")
            pending = null
            h.removeCallbacks(actionTimeout)
            emitFeedback(a, Feedback.ERROR)
            return
        }
        // OK. Para ações sem mudança de estado, já é sucesso; as demais esperam a FEB3.
        if (a?.expected == null) {
            pending = null
            h.removeCallbacks(actionTimeout)
            emitFeedback(a, Feedback.OK)
        }
    }

    /** Confere o estado esperado na FEB3 depois de um comando (verde ao confirmar). */
    fun checkPending(s: Status) {
        val a = pending ?: return
        val exp = a.expected ?: return
        if (s.state == exp) {
            pending = null
            h.removeCallbacks(actionTimeout)
            emitFeedback(a, Feedback.OK)
        }
        // falha (estado não mudou) fica para o actionTimeout
    }

    // Configuração de presença lida da moto (null = ainda não lida nesta conexão)
    var distance: Int? = null
    var distanceReadSeq = 0L       // incrementa a cada leitura recebida
    var presenceOnMoto: Boolean? = null

    /** Resposta da moto ao 20 31 (ativar/desativar presença): incrementa a cada resposta. */
    var presenceAckSeq = 0L
    var presenceAckOk = false

    /** Tela do app visível (com ela aberta o monitoramento nunca é pausado). */
    var uiVisible = false

    /** Proximidade informada pelo sistema (CDM): true perto, false longe, null sem aviso. */
    var motoNearby: Boolean? = null

    /** Quando o MotoService começou (carência para conectar antes de avaliar a distância). */
    var serviceStartedAt = 0L

    /** Últimas leituras de sinal da conexão (dBm), mais recente no fim. */
    val rssiSamples = ArrayDeque<Int>()

    fun pushRssi(v: Int) {
        rssiSamples.addLast(v)
        while (rssiSamples.size > 4) rssiSamples.removeFirst()
    }

    fun rssiAvg(): Int? = if (rssiSamples.isEmpty()) null else rssiSamples.average().toInt()

    /** Incrementa quando o usuário fecha o app pela notificação; a tela aberta se fecha. */
    var quitSeq = 0L
        private set

    fun requestQuit() {
        quitSeq++
        changed()
    }

    fun resetConnection() {
        status = null // a tela só mostra a moto com leitura desta conexão
        distance = null
        presenceOnMoto = null
        sessionOk = false
        pending = null
        h.removeCallbacks(actionTimeout)
    }
}
