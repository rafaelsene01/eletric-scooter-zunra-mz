package com.rafael.moto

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
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Serviço em primeiro plano: mantém a conexão com a moto, lê a bateria e
 * dispara o alerta, mesmo com a tela apagada.
 */
class MotoService : Service(), MotoBle.Listener {

    companion object {
        private const val CH_STATUS = "status"
        /** Canal com som da 2.3 (desfeito): apagado ao iniciar. */
        private const val CH_ARRIVAL_OLD = "arrival"
        private const val NOTIF_ID = 1

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, MotoService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, MotoService::class.java))
        }

        /** Serviço em execução (para mostrar/esconder a notificação sem desconectar). */
        @Volatile
        var instance: MotoService? = null
            private set

        private val ptBR: Locale = Locale.forLanguageTag("pt-BR")
        fun volts(v: Double): String = String.format(ptBR, "%.1f V", v)
    }

    private lateinit var prefs: Prefs
    private lateinit var ble: MotoBle
    private lateinit var battery: BatteryMonitor
    private var bleStarted = false
    private var lastNotifText = ""
    /** Encerrando: não repostar a notificação (senão ela "volta" depois de deslizar). */
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        battery = BatteryMonitor(prefs.warnV.toDouble())
        createChannels()
        ble = MotoBle(this, this)
        instance = this
        MotoHub.controller = ble
        MotoHub.serviceStartedAt = SystemClock.elapsedRealtime()
        MotoHub.rssiSamples.clear()
        PresenceWatcher.stopScan(this) // monitorando de verdade: a busca leve não é mais necessária
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!foreground) onAppear()
        foreground = true
        lastNotifText = ""
        if (!bleStarted) {
            bleStarted = true
            ble.start()
            h.postDelayed(presenceCheck, 30_000)
        }
        return START_STICKY
    }

    // Modo "só perto da moto": a cada 30 s confere se ainda há motivo para monitorar
    // (cobre o caso de a moto sumir enquanto ainda estava conectada).
    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private val presenceCheck = object : Runnable {
        override fun run() {
            PresenceWatcher.evaluate(this@MotoService)
            if (!stopping) h.postDelayed(this, 30_000)
        }
    }

    // ------------------------------------------------------------------ notificação visível ou não

    /**
     * Longe da moto o serviço NÃO para: só esconde a notificação e segue em segundo plano
     * com a conexão pendente (autoConnect). Com a presença ativa a moto para de anunciar e
     * só aceita conexão do celular pareado — buscar não a encontra; a conexão pendente sim.
     * Isso também mantém o desbloqueio por presença funcionando na volta.
     * Ficar em segundo plano sem notificação depende da autorização do Companion Device.
     */
    val isForeground: Boolean get() = foreground
    private var foreground = false

    /** Fechado pela notificação: escondida até a conexão cair (próxima aproximação). */
    private var snoozed = false

    fun clearSnooze() { snoozed = false }

    fun snooze() {
        snoozed = true
        setVisible(false)
    }

    fun setVisible(show: Boolean) {
        if (show && !snoozed) promote() else demote()
    }

    private fun promote() {
        if (foreground || stopping) return
        if (goForeground()) {
            onAppear()
            foreground = true
            lastNotifText = ""
            updateNotification()
            MotoHub.addLog("Notificação: mostrando")
        }
    }

    private fun demote() {
        if (!foreground || stopping) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        MotoHub.addLog("Notificação: escondida (segue conectando em segundo plano)")
    }

    // ------------------------------------------------------------------ vibração de bateria baixa

    /**
     * Três vibrações curtas, uma vez por aparição da notificação:
     * - ao aparecer: se a voltagem estiver abaixo do aviso;
     * - já visível: se cair a 0,5 V abaixo do aviso.
     * Depois de vibrar, só volta a vibrar quando a notificação sumir e aparecer de novo
     * (ex.: afastou da moto e voltou). Voltagem = de repouso (a aceleração afunda a tensão
     * por instantes e faria vibrar à toa); antes dela ficar pronta, a leitura atual.
     */
    private var lowVibrated = false
    private var appearChecked = false

    private fun onAppear() {
        lowVibrated = false
        appearChecked = false
        h.post { checkLowVibe() } // depois de marcar a notificação como visível
    }

    private fun checkLowVibe() {
        if (!foreground || lowVibrated || stopping) return
        val s = MotoHub.status ?: return // sem leitura nesta conexão ainda: espera a primeira
        // ao aparecer: leitura nova (a de repouso guardada pode ser de antes de se afastar);
        // depois: repouso, para a aceleração não fazer vibrar à toa
        val v = if (!appearChecked) s.volts else (MotoHub.restVolts ?: s.volts)
        val warn = prefs.warnV.toDouble()
        val trigger = if (!appearChecked) v < warn else v <= warn - 0.5
        appearChecked = true
        if (!trigger) return
        lowVibrated = true
        MotoHub.addLog("Vibração: bateria ${volts(v)} (aviso ${volts(warn)})")
        vibrateShort()
    }

    private fun vibrateShort() {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(android.os.Vibrator::class.java)
            } ?: return
            // três vibrações curtas: 150 ms ligado, 120 ms pausa (sem repetir)
            val effect = android.os.VibrationEffect.createWaveform(
                longArrayOf(0, 150, 120, 150, 120, 150), -1,
            )
            if (Build.VERSION.SDK_INT >= 33) {
                vib.vibrate(effect, android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_NOTIFICATION))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(
                    effect,
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build(),
                )
            }
        } catch (e: Exception) {
            MotoHub.error("Vibracao", "Não deu para vibrar", e)
        }
    }

    override fun onDestroy() {
        MotoHub.addLog("Serviço encerrado")
        instance = null
        h.removeCallbacks(presenceCheck)
        stopping = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        ble.stop()
        MotoHub.controller = null
        MotoHub.resetConnection()
        MotoHub.conn = ConnState.OFF
        MotoHub.changed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------ MotoBle.Listener

    override fun onConn(state: ConnState) {
        MotoHub.conn = if (state == ConnState.CONNECTED && MotoHub.sessionOk) ConnState.READY else state
        if (MotoHub.conn == ConnState.READY) MotoHub.markReady()
        if (state != ConnState.CONNECTED && state != ConnState.READY) MotoHub.resetConnection()
        MotoHub.changed()
        updateNotification()
    }

    override fun onSession(ok: Boolean, msg: String) {
        MotoHub.sessionOk = ok
        if (msg.isNotEmpty()) MotoHub.addLog(msg)
        // A tela mostra só a última FALHA (continua visível enquanto reconecta).
        if (ok) MotoHub.sessionMsg = "" else if (msg.isNotEmpty()) MotoHub.sessionMsg = msg
        if (ok) { MotoHub.conn = ConnState.READY; MotoHub.markReady() }
        // Presença desativada no app → garante desativada na moto também. Antes da 2.3.3 o
        // "desativar" podia não chegar (o desparear derrubava a conexão antes da resposta) e a
        // moto seguia destravando/travando sozinha ao conectar. 20 31 00 = comando do app oficial.
        if (ok && !prefs.presenceOn) ble.sendConfig(Protocol.CMD_PRESENCE, 0, "garante presença desligada (20 31 00)")
        else if (MotoHub.conn == ConnState.READY) MotoHub.conn = ConnState.CONNECTED
        // perdeu a sessão (ex.: afastou): reavalia logo; e acaba a "soneca" do Fechar
        if (!ok) {
            snoozed = false
            h.postDelayed({ if (!stopping) PresenceWatcher.evaluate(this) }, 3_000)
        }
        MotoHub.changed()
        updateNotification()
    }

    override fun onStatus(s: Status) {
        battery.warnV = prefs.warnV.toDouble()
        val before = battery.level
        val changed = battery.add(SystemClock.elapsedRealtime(), s.volts)

        MotoHub.status = s
        MotoHub.statusAt = SystemClock.elapsedRealtime()
        MotoHub.restVolts = battery.restVolts
        MotoHub.battery = battery.level
        MotoHub.checkPending(s)
        MotoHub.changed()

        if (changed != null) onBatteryLevel(before, changed)
        updateNotification()
        checkLowVibe()
    }

    override fun onReply(r: Protocol.Reply, raw: ByteArray) {
        when (r.cmd) {
            Protocol.CMD_ACTION -> MotoHub.onActionReply(r.ok, Protocol.hex(raw))
            Protocol.CMD_DISTANCE_READ -> if (r.data.size == 1) {
                val d = r.data[0].toInt() and 0xFF
                // com a presença desligada a moto responde 0: não é a distância configurada
                if (prefs.presenceOn) {
                    MotoHub.distance = d
                    prefs.presenceDistance = d
                }
                MotoHub.distanceReadSeq++
                MotoHub.addLog("Distância da presença na moto: $d" + if (prefs.presenceOn) "" else " (presença desligada: ignorado)")
            }
            Protocol.CMD_PRESENCE_READ -> if (r.data.size == 1) {
                MotoHub.presenceOnMoto = r.data[0].toInt() == 1
                MotoHub.addLog("Presença na moto: ${Protocol.hex(raw)}")
            }
            Protocol.CMD_DISTANCE -> if (!r.ok) MotoHub.error("Presenca.distancia", "Moto recusou a distância: ${Protocol.hex(raw)}")
            Protocol.CMD_PRESENCE -> {
                MotoHub.presenceAckOk = r.ok
                MotoHub.presenceAckSeq++
                MotoHub.addLog("Moto respondeu à presença (20 31): ${if (r.ok) "ok" else Protocol.hex(raw)}")
            }
        }
    }

    override fun onRssi(rssi: Int) {
        MotoHub.pushRssi(rssi)
        PresenceWatcher.evaluate(this) // saiu da distância de ativação? pausa
    }

    override fun onLog(line: String) {
        MotoHub.addLog(line)
    }

    override fun onError(where: String, msg: String, t: Throwable?) {
        MotoHub.error(where, msg, t)
    }

    override fun onPaired(token: String) {
        MotoHub.sessionMsg = ""
        MotoHub.actionMsg = "Pareado com a moto"
        MotoHub.markPaired()
        MotoHub.changed()
        // Sem notificação separada: o sucesso aparece na tela (animação).
    }

    // ------------------------------------------------------------------ alerta

    private fun onBatteryLevel(before: BatteryLevel, now: BatteryLevel) {
        val rest = battery.restVolts ?: return
        MotoHub.addLog("Bateria: ${before.label} → ${now.label} (repouso ${volts(rest)})")
    }

    // ------------------------------------------------------------------ notificações

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Status da moto", NotificationManager.IMPORTANCE_LOW)
        )
        nm.deleteNotificationChannel(CH_ARRIVAL_OLD) // som de chegada da 2.3, desfeito
    }

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun quitIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this, 1,
            Intent(this, QuitReceiver::class.java).setAction(QuitReceiver.ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** Título da notificação = status da moto (ou o estado da conexão). */
    private fun notifTitle(): String {
        val s = MotoHub.status
        return when (MotoHub.conn) {
            ConnState.READY, ConnState.CONNECTED -> {
                val base = s?.state?.label ?: "Conectado"
                if (MotoHub.battery == BatteryLevel.LOW) "$base · Recarregue" else base
            }
            ConnState.WAITING -> "Procurando a moto…"
            ConnState.PAIR_WAIT -> "Desligue e ligue a moto para parear"
            ConnState.PAIRING -> "Pareando…"
            ConnState.OFF -> "Parado"
        }
    }

    /** Conteúdo = carga e autonomia (a % já indica se precisa carregar). */
    private fun notifContent(): String {
        if (MotoHub.conn != ConnState.READY && MotoHub.conn != ConnState.CONNECTED) return ""
        // mesma regra da tela: repouso quando houver; antes disso, a leitura atual
        val rest = MotoHub.restVolts ?: MotoHub.status?.volts ?: return ""
        val pct = BatteryMonitor.socPercent(rest, prefs.minV.toDouble(), prefs.maxV.toDouble())
        val km = BatteryMonitor.rangeKm(rest, prefs.minV.toDouble(), prefs.maxV.toDouble(), prefs.fullRangeKm.toDouble())
        return "~$pct% · ~$km km"
    }

    private fun buildStatusNotification(): Notification =
        NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_moto)
            .setContentTitle(notifTitle())
            .setContentText(notifContent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            // Android 14+ deixa deslizar a notificação do serviço: isso fecha o app
            // (antes ela voltava na próxima leitura). O botão vale para qualquer versão.
            .setDeleteIntent(quitIntent())
            .addAction(R.drawable.ic_close, "Fechar", quitIntent())
            .build()

    private fun goForeground(): Boolean {
        val n = buildStatusNotification()
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, n)
            }
            true
        } catch (e: Exception) {
            // Ex.: sem BLUETOOTH_CONNECT no Android 14+ ou início em segundo plano não permitido
            MotoHub.error("MotoService.iniciar", "Não deu para iniciar o serviço em primeiro plano", e)
            false
        }
    }

    private fun updateNotification() {
        if (stopping || !foreground) return // escondida: não repostar
        val key = notifTitle() + "|" + notifContent()
        if (key == lastNotifText) return
        lastNotifText = key
        notify(NOTIF_ID, buildStatusNotification())
    }

    private fun notify(id: Int, n: Notification) {
        try {
            getSystemService(NotificationManager::class.java)?.notify(id, n)
        } catch (_: SecurityException) {
            // sem POST_NOTIFICATIONS: segue sem notificar
        }
    }
}
