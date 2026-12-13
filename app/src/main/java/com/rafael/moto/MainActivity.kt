package com.rafael.moto

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.animation.PropertyValuesHolder
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class Screen { MOTO, CONNECTING, PAIR, SUCCESS }

    private companion object {
        /** Abaixo disso o anel/barra ficam laranja (só visual; o alerta real continua sendo o "aviso"). */
        const val MID_PCT = 50
    }

    /** ControlActionCard: card + ícone + texto. [base] = cor do ícone no estado atual. */
    private class Cell(val card: MaterialCardView, val icon: ImageView, val label: TextView) {
        var base = 0
        var flashing = false
    }

    private lateinit var prefs: Prefs

    // paleta (resolvida no tema atual; trocar o tema recria a tela)
    private var cPrimary = 0
    private var cAlert = 0
    private var cMid = 0
    private var cText = 0
    private var cTextSecondary = 0
    private var cIcon = 0
    private var cCard = 0
    private var cStroke = 0

    // cabeçalho + card de bateria
    private lateinit var ivStatus: ImageView
    private lateinit var tvPct: TextView
    private lateinit var tvRange: TextView
    private lateinit var tvState: TextView
    private lateinit var pbCharge: LinearProgressIndicator
    private lateinit var ring: BatteryRingView
    private lateinit var ivBatteryIcon: ImageView

    private lateinit var ivSilentHeader: ImageView

    // controle
    private lateinit var cells: Map<Action, Cell>
    private lateinit var silentCell: Cell

    // presença
    private lateinit var btnPresence: ImageButton
    private lateinit var pbBond: View

    // avançado
    private lateinit var etMin: EditText
    private lateinit var etWarn: EditText
    private lateinit var etMax: EditText
    private lateinit var etRange: EditText

    private var lastFeedbackSeq = 0L
    private var quitSeqSeen = 0L

    // modal de presença
    private class PresenceViews(
        val icon: ImageView, val status: TextView, val body: TextView, val box: View,
        val loading: View, val value: TextView, val slider: Slider, val hint: TextView,
    )
    private var presenceDialog: AlertDialog? = null
    private var dpViews: PresenceViews? = null
    private var dpTouching = false
    private var dpReading = false          // esperando resposta do 20 32
    private var dpReadAt = 0L
    private var dpSeqAtRequest = 0L
    private var dpReadFailed = false
    private var dpWritten: Int? = null     // último valor gravado, aguardando releitura
    private var dpConfirmed: Boolean? = null // releitura confirmou o valor gravado?

    // botão aguardando retorno da moto
    private var pendingCell: Cell? = null
    private var pendingAnim: ObjectAnimator? = null

    // telas
    private lateinit var screenMoto: View
    private lateinit var screenConnecting: View
    private lateinit var screenPair: View
    private lateinit var screenSuccess: View
    private lateinit var tvConnectingSub: TextView
    private lateinit var ivPairIcon: ImageView
    private lateinit var tvPairTitle: TextView
    private lateinit var tvPairBody: TextView
    private lateinit var ivCheck: ImageView
    private lateinit var tvSuccess: TextView

    private var currentScreen: Screen? = null
    private var pulse: ObjectAnimator? = null

    private val ui = Handler(Looper.getMainLooper())
    private val hubListener: () -> Unit = { render() }

    /** Fica registrado do onCreate ao onDestroy: fecha a tela mesmo em segundo plano. */
    private val quitListener: () -> Unit = {
        if (MotoHub.quitSeq != quitSeqSeen) {
            quitSeqSeen = MotoHub.quitSeq
            finishAndRemoveTask()
        }
    }

    // diálogo do sistema "Permitir que o Funride v2 gerencie a moto" (proximidade)
    private val cdmLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
            if (r.resultCode != RESULT_OK) {
                Toast.makeText(
                    this,
                    "Sem essa permissão, a notificação não liga e desliga sozinha perto da moto.",
                    Toast.LENGTH_LONG,
                ).show()
            }
            // sucesso: o PresenceWatcher recebe onAssociationCreated e liga a vigilância
            renderPresenceDialog()
        }
    private var cdmAsked = false

    /**
     * Liga o monitoramento automático por proximidade (pede a autorização do sistema uma
     * vez por sessão do app). Vale com a presença ativa ou não.
     */
    private fun ensurePresenceWatch() {
        if (Build.VERSION.SDK_INT < 33) return
        // uma vez por sessão (ou ao reativar a presença). Sem isso, religar a
        // vigilância gerava log → redesenho → religar… em laço infinito (82 mil vezes).
        if (cdmAsked) return
        cdmAsked = true
        if (PresenceWatcher.association(this) != null) {
            PresenceWatcher.heal(this) // já autorizado: só garante a vigilância ligada
            return
        }
        PresenceWatcher.ensure(this) { sender ->
            try {
                cdmLauncher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (e: Exception) {
                MotoHub.error("Proximidade.dialogo", "Não deu para abrir a autorização", e)
            }
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasBlePermissions()) startMonitor()
            else Toast.makeText(this, "Sem a permissão de Bluetooth o app não conecta na moto", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        quitSeqSeen = MotoHub.quitSeq
        MotoHub.addListener(quitListener)
        PresenceWatcher.heal(this) // religa a vigilância de proximidade se estiver autorizada
        applyTheme()
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.screenRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        screenMoto = findViewById(R.id.screenMoto)
        screenConnecting = findViewById(R.id.screenConnecting)
        screenPair = findViewById(R.id.screenPair)
        screenSuccess = findViewById(R.id.screenSuccess)
        tvConnectingSub = findViewById(R.id.tvConnectingSub)
        ivPairIcon = findViewById(R.id.ivPairIcon)
        tvPairTitle = findViewById(R.id.tvPairTitle)
        tvPairBody = findViewById(R.id.tvPairBody)
        ivCheck = findViewById(R.id.ivCheck)
        tvSuccess = findViewById(R.id.tvSuccess)

        cPrimary = ContextCompat.getColor(this, R.color.fr_primary)
        cAlert = ContextCompat.getColor(this, R.color.fr_alert)
        cMid = ContextCompat.getColor(this, R.color.fr_mid)
        cText = ContextCompat.getColor(this, R.color.fr_text)
        cTextSecondary = ContextCompat.getColor(this, R.color.fr_text_secondary)
        cIcon = ContextCompat.getColor(this, R.color.fr_icon)
        cCard = ContextCompat.getColor(this, R.color.fr_card)
        cStroke = ContextCompat.getColor(this, R.color.fr_stroke)

        ivStatus = findViewById(R.id.ivStatus)
        ivSilentHeader = findViewById(R.id.ivSilentHeader)
        tvPct = findViewById(R.id.tvPct)
        tvRange = findViewById(R.id.tvRange)
        tvState = findViewById(R.id.tvState)
        pbCharge = findViewById(R.id.pbCharge)
        ring = findViewById(R.id.ringBattery)
        ivBatteryIcon = findViewById(R.id.ivBatteryIcon)
        btnPresence = findViewById(R.id.btnPresence)
        pbBond = findViewById(R.id.pbBond)
        etMin = findViewById(R.id.etMin)
        etWarn = findViewById(R.id.etWarn)
        etMax = findViewById(R.id.etMax)
        etRange = findViewById(R.id.etRange)
        // recorta a onda decorativa nos cantos arredondados do card
        findViewById<View>(R.id.cardBattery).clipToOutline = true

        cells = mapOf(
            Action.UNLOCK to setupCell(R.id.cellUnlock, R.drawable.ic_unlock, "Destravar") { onAction(Action.UNLOCK) },
            Action.LOCK to setupCell(R.id.cellLock, R.drawable.ic_lock, "Travar") { onAction(Action.LOCK) },
            Action.POWER_ON to setupCell(R.id.cellPower, R.drawable.ic_power, "Ligar") { onAction(Action.POWER_ON) },
            Action.SEAT to setupCell(R.id.cellSeat, R.drawable.ic_seat, "Banco") { onAction(Action.SEAT) },
            Action.LOCATE to setupCell(R.id.cellLocate, R.drawable.ic_locate, "Localizar") { onAction(Action.LOCATE) },
        )
        silentCell = setupCell(R.id.cellSilent, R.drawable.ic_sound, "Silêncio") { onSilentClick() }

        btnPresence.setOnClickListener { onPresenceClick() }
        findViewById<ImageButton>(R.id.btnTheme).setOnClickListener {
            // cicla: claro (1) → escuro (2) → automático (0) → claro…
            prefs.themeMode = when (prefs.themeMode) {
                1 -> 2
                2 -> 0
                else -> 1
            }
            val nome = when (prefs.themeMode) { 2 -> "escuro"; 0 -> "automático"; else -> "claro" }
            Toast.makeText(this, "Tema: $nome", Toast.LENGTH_SHORT).show()
            applyTheme() // o AppCompat recria a tela no novo tema
        }

        val advanced = findViewById<View>(R.id.advanced)
        val ivChevron = findViewById<ImageView>(R.id.ivChevron)
        val motoContent = findViewById<ViewGroup>(R.id.motoContent)
        val cardAdvanced = findViewById<View>(R.id.cardAdvanced)
        val advHeader = findViewById<View>(R.id.advHeader)
        advHeader.contentDescription = "Avançado, recolhido"
        advHeader.setOnClickListener {
            val show = advanced.visibility != View.VISIBLE
            TransitionManager.beginDelayedTransition(motoContent, AutoTransition().setDuration(220))
            advanced.visibility = if (show) View.VISIBLE else View.GONE
            ivChevron.animate().rotation(if (show) 0f else -90f).setDuration(220).start()
            advHeader.contentDescription = if (show) "Avançado, expandido" else "Avançado, recolhido"
            if (show) {
                // rola até o fim do painel para os campos e o Salvar ficarem visíveis
                val scroll = motoContent.parent as? ScrollView
                scroll?.postDelayed({ scroll.smoothScrollTo(0, cardAdvanced.bottom) }, 240)
            }
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener { saveSettings() }
        etMin.setText(prefs.minV.toString())
        etWarn.setText(prefs.warnV.toString())
        etMax.setText(prefs.maxV.toString())
        etRange.setText(prefs.fullRangeKm.toString())

        // o app monitora sempre; sem botão de ligar/desligar
        prefs.monitorOn = true
        if (hasBlePermissions()) startMonitor()
        else if (savedInstanceState == null) permLauncher.launch(requiredPermissions())
    }

    private fun applyTheme() {
        AppCompatDelegate.setDefaultNightMode(
            when (prefs.themeMode) {
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                0 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_NO
            }
        )
    }

    private fun setupCell(cellId: Int, icon: Int, label: String, onClick: () -> Unit): Cell {
        val card = findViewById<MaterialCardView>(cellId)
        val iv = card.findViewById<ImageView>(R.id.icIcon)
        val lbl = card.findViewById<TextView>(R.id.icLabel)
        iv.setImageResource(icon)
        lbl.text = label
        card.contentDescription = label
        card.setOnClickListener { onClick() }
        val cell = Cell(card, iv, lbl)
        setCellBase(cell, cIcon)
        return cell
    }

    /** Cor do ícone no estado normal (cinza) ou destacado (verde). Não mexe durante o flash. */
    private fun setCellBase(cell: Cell, color: Int) {
        cell.base = color
        if (!cell.flashing) cell.icon.imageTintList = ColorStateList.valueOf(color)
    }

    private fun setCellEnabled(cell: Cell, enabled: Boolean) {
        cell.card.isEnabled = enabled
        cell.card.alpha = if (enabled) 1f else 0.45f
    }

    private fun startMonitor() {
        prefs.pollMs = 2000
        if (MotoHub.controller == null) MotoService.start(this)
    }

    override fun onStart() {
        super.onStart()
        MotoHub.uiVisible = true
        // o monitoramento pode ter sido pausado (longe da moto): abrir a tela religa
        if (hasBlePermissions()) { prefs.monitorOn = true; startMonitor() }
        PresenceWatcher.evaluate(this) // serviço rodando escondido: mostra a notificação
        MotoHub.addListener(hubListener)
        ContextCompat.registerReceiver(
            this, bondReceiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (hasBlePermissions()) prefs.pollMs = 2000 // tela aberta: leitura rápida
        lastFeedbackSeq = MotoHub.feedbackSeq // não pisca um feedback antigo ao voltar
        render()
        ui.post(tick)
    }

    override fun onStop() {
        MotoHub.removeListener(hubListener)
        ui.removeCallbacks(tick)
        stopPending()
        prefs.pollMs = 20_000 // segundo plano: a cada 20 s
        try { unregisterReceiver(bondReceiver) } catch (_: Exception) {}
        MotoHub.uiVisible = false
        // modo "só perto da moto": saiu da tela longe dela → desliga e tira a notificação
        PresenceWatcher.evaluate(this)
        super.onStop()
    }

    private val tick = object : Runnable {
        override fun run() {
            render()
            ui.postDelayed(this, 1_000)
        }
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            render()
            // pareou o Bluetooth para a presença → agora dá para associar no CDM
            if (BondManager.isBonded(this@MainActivity)) ensurePresenceWatch()
        }
    }

    // ------------------------------------------------------------------ seleção de tela

    private var rendering = false
    private var renderAgain = false

    /**
     * Redesenha a tela. Protegido contra reentrância: qualquer envio para a moto gera log,
     * o log avisa a tela, e isso chamaria render() de dentro do próprio render().
     */
    private fun render() {
        if (rendering) { renderAgain = true; return }
        rendering = true
        try {
            renderNow()
        } finally {
            rendering = false
        }
        if (renderAgain) {
            renderAgain = false
            ui.post { render() }
        }
    }

    private fun renderNow() {
        renderMotoContent()

        val conn = MotoHub.conn
        val successActive = MotoHub.pairSuccessAt > 0 &&
            SystemClock.elapsedRealtime() - MotoHub.pairSuccessAt < 2_200

        if (MotoHub.awaitingReadyAfterPair &&
            SystemClock.elapsedRealtime() - MotoHub.pairedAt > 25_000) {
            MotoHub.awaitingReadyAfterPair = false
        }

        val target = when {
            successActive -> Screen.SUCCESS
            conn == ConnState.PAIR_WAIT || conn == ConnState.PAIRING ||
                MotoHub.awaitingReadyAfterPair -> Screen.PAIR
            // só libera a tela com a sessão aberta E a primeira leitura desta conexão
            MotoHub.sessionOk && MotoHub.status != null -> Screen.MOTO
            else -> Screen.CONNECTING
        }
        showScreen(target)
        // primeira conexão sem autorização de proximidade: pede ao Android (1x por sessão)
        if (target == Screen.MOTO && !cdmAsked && Build.VERSION.SDK_INT >= 33) {
            ui.post { ensurePresenceWatch() }
        }
        if (target == Screen.CONNECTING) tvConnectingSub.text =
            if (MotoHub.sessionOk) "Conectado! Lendo os dados da moto…"
            else "Deixe a moto ligada e por perto.\nConectando automaticamente…"
        if (target == Screen.PAIR) renderPair()
    }

    private fun showScreen(target: Screen) {
        if (target == currentScreen) return
        currentScreen = target
        screenMoto.visibility = if (target == Screen.MOTO) View.VISIBLE else View.GONE
        screenConnecting.visibility = if (target == Screen.CONNECTING) View.VISIBLE else View.GONE
        screenPair.visibility = if (target == Screen.PAIR) View.VISIBLE else View.GONE
        screenSuccess.visibility = if (target == Screen.SUCCESS) View.VISIBLE else View.GONE

        if (target == Screen.PAIR) startPulse() else stopPulse()
        if (target == Screen.SUCCESS) {
            playSuccess()
            ui.postDelayed({ render() }, 2_300)
        }
    }

    private fun renderPair() {
        when {
            MotoHub.awaitingReadyAfterPair -> {
                tvPairTitle.text = "Quase lá…"
                tvPairBody.text = "Pareado! Reconectando e liberando os controles…"
            }
            MotoHub.conn == ConnState.PAIRING -> {
                tvPairTitle.text = "Pareando…"
                tvPairBody.text = "Encontrei a moto. Registrando o Funride como dono…"
            }
            else -> {
                tvPairTitle.text = "Procurando a moto…"
                tvPairBody.text = "Coloque a moto em modo de pareamento:\n" +
                    "DESLIGUE e LIGUE a moto.\n\n" +
                    "Assim que ela aparecer, o Funride pareia sozinho."
            }
        }
    }

    // ------------------------------------------------------------------ conteúdo da moto

    private fun renderMotoContent() {
        val s = MotoHub.status
        // tensão de repouso (janela de 20 s); até ela existir, a leitura atual da moto.
        // O alerta "recarregue" (low) continua só com a de repouso.
        val rest = MotoHub.restVolts ?: s?.volts
        val low = MotoHub.battery == BatteryLevel.LOW

        // ---- bateria: mesmos cálculos de antes (BatteryMonitor), só a apresentação mudou
        var pct: Int? = null
        if (rest == null) {
            tvPct.text = "—%"
            tvRange.text = "Calculando carga…"
            pbCharge.setProgressCompat(0, false)
        } else {
            val min = prefs.minV.toDouble(); val max = prefs.maxV.toDouble()
            pct = BatteryMonitor.socPercent(rest, min, max)
            val km = BatteryMonitor.rangeKm(rest, min, max, prefs.fullRangeKm.toDouble())
            tvPct.text = "$pct%"
            tvRange.text = "Autonomia ~ $km km"
            pbCharge.setProgressCompat(pct, true)
        }
        // cor de estado (só visual): abaixo do aviso = vermelho; abaixo de 50% = laranja; senão verde
        val stateColor = when {
            low -> cAlert
            pct != null && pct < MID_PCT -> cMid
            else -> cPrimary
        }
        ring.setProgress(pct)
        ring.setProgressColor(stateColor)
        ivBatteryIcon.imageTintList = ColorStateList.valueOf(stateColor)
        pbCharge.setIndicatorColor(stateColor)
        // % e km ficam vermelhos abaixo do aviso (pedido anterior)
        tvPct.setTextColor(if (low) cAlert else cText)
        tvRange.setTextColor(if (low) cAlert else cText)

        // ---- cabeçalho: ícone de estado + "Estado • voltagem"
        if (s == null) {
            ivStatus.setImageResource(R.drawable.ic_lock)
            ivStatus.imageTintList = ColorStateList.valueOf(cTextSecondary)
            tvState.text = "—"
            ivSilentHeader.visibility = View.GONE
        } else {
            ivStatus.setImageResource(
                when (s.state) {
                    LockState.ON -> R.drawable.ic_power
                    LockState.UNLOCKED -> R.drawable.ic_unlock
                    else -> R.drawable.ic_lock
                }
            )
            ivStatus.imageTintList = ColorStateList.valueOf(
                if (s.state == LockState.UNKNOWN) cTextSecondary else cPrimary
            )
            tvState.text = buildString {
                append(s.state.label)
                if (s.state == LockState.UNKNOWN) append(" (0x%02x)".format(s.rawState))
                rest?.let { append(" • ${MotoService.volts(it)}") }
            }
            ivSilentHeader.visibility = if (s.silent) View.VISIBLE else View.GONE
        }

        // ---- comandos: ícones sempre cinza (o estado da trava já aparece no cabeçalho);
        // só o Silêncio fica verde quando ativo (renderSilent)
        cells.values.forEach { cell ->
            setCellEnabled(cell, MotoHub.sessionOk)
            setCellBase(cell, cIcon)
        }
        renderSilent()
        renderPresence()
        renderPending()
        maybeFlash()
    }

    /** Anima (sem mudar cor) o botão cuja ação ainda espera retorno da moto. */
    private fun renderPending() {
        val target = when (val p = MotoHub.pendingAction) {
            null -> null
            Action.SILENT_ON, Action.SILENT_OFF -> silentCell
            else -> cells[p]
        }
        if (target === pendingCell) return
        stopPending()
        if (target != null) startPending(target)
    }

    private fun startPending(cell: Cell) {
        pendingCell = cell
        val a = ObjectAnimator.ofPropertyValuesHolder(
            cell.icon,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 0.8f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.8f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.4f),
        )
        a.duration = 420
        a.repeatCount = ObjectAnimator.INFINITE
        a.repeatMode = ObjectAnimator.REVERSE
        a.start()
        pendingAnim = a
    }

    private fun stopPending() {
        pendingAnim?.cancel()
        pendingAnim = null
        pendingCell?.icon?.apply { scaleX = 1f; scaleY = 1f; alpha = 1f }
        pendingCell = null
    }

    /** Pisca o card quando a moto responde: verde (ok) ou vermelho (erro). Sem retorno: nada. */
    private fun maybeFlash() {
        if (MotoHub.feedbackSeq == lastFeedbackSeq) return
        lastFeedbackSeq = MotoHub.feedbackSeq
        val a = MotoHub.feedbackAction
        val cell = when (a) {
            Action.SILENT_ON, Action.SILENT_OFF -> silentCell
            else -> a?.let { cells[it] }
        } ?: return
        when (MotoHub.feedbackResult) {
            MotoHub.Feedback.OK -> flashCell(cell, true)
            MotoHub.Feedback.ERROR -> flashCell(cell, false)
            MotoHub.Feedback.NONE -> Unit // já voltou ao normal (renderPending parou a animação)
        }
    }

    private fun flashCell(cell: Cell, ok: Boolean) {
        val color = if (ok) cPrimary else cAlert
        val dp = resources.displayMetrics.density
        cell.flashing = true
        val va = ValueAnimator.ofFloat(1f, 0f)
        va.duration = 900
        va.addUpdateListener {
            val f = it.animatedValue as Float
            cell.card.setStrokeColor(ColorUtils.blendARGB(cStroke, color, f))
            cell.card.setStrokeWidth((dp * (1f + f)).roundToInt())
            cell.card.setCardBackgroundColor(ColorUtils.blendARGB(cCard, color, 0.10f * f))
            cell.icon.imageTintList = ColorStateList.valueOf(ColorUtils.blendARGB(cell.base, color, f))
        }
        va.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                cell.flashing = false
                cell.card.setStrokeColor(cStroke)
                cell.card.setStrokeWidth(dp.roundToInt())
                cell.card.setCardBackgroundColor(cCard)
                cell.icon.imageTintList = ColorStateList.valueOf(cell.base)
            }
        })
        va.start()
        cell.icon.animate().scaleX(1.25f).scaleY(1.25f).setDuration(110).withEndAction {
            cell.icon.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
        }.start()
    }

    private fun renderSilent() {
        val silent = MotoHub.status?.silent ?: prefs.silentOn
        silentCell.icon.setImageResource(if (silent) R.drawable.ic_mute else R.drawable.ic_sound)
        silentCell.label.text = "Silêncio"
        silentCell.card.contentDescription = if (silent) "Silêncio ativado. Toque para desativar" else "Silêncio desativado. Toque para ativar"
        setCellBase(silentCell, if (silent) cPrimary else cIcon)
        setCellEnabled(silentCell, MotoHub.sessionOk)
    }

    private fun renderPresence() {
        val bonding = BondManager.state(this) == BluetoothDevice.BOND_BONDING
        pbBond.visibility = if (bonding) View.VISIBLE else View.GONE
        btnPresence.visibility = if (bonding) View.INVISIBLE else View.VISIBLE
        val on = prefs.presenceOn
        btnPresence.imageTintList = ColorStateList.valueOf(
            if (on) cPrimary else ColorUtils.setAlphaComponent(cTextSecondary, 0x99)
        )
        btnPresence.contentDescription =
            if (on) "Desbloqueio por presença ativo" else "Desbloqueio por presença desativado"
        renderPresenceDialog()
    }

    private fun onAction(a: Action) {
        MotoHub.requestAction(a)
    }

    private fun onSilentClick() {
        val turnOn = !(MotoHub.status?.silent ?: prefs.silentOn)
        val a = if (turnOn) Action.SILENT_ON else Action.SILENT_OFF
        if (MotoHub.requestAction(a)) { prefs.silentOn = turnOn; render() }
    }

    // ------------------------------------------------------------------ presença (bonding)

    private fun onPresenceClick() = showPresenceDialog()

    // ------------------------------------------------------------------ modal de presença

    private fun showPresenceDialog() {
        if (presenceDialog?.isShowing == true) return
        val v = layoutInflater.inflate(R.layout.dialog_presence, null)
        val pv = PresenceViews(
            v.findViewById(R.id.dpIcon), v.findViewById(R.id.dpStatus), v.findViewById(R.id.dpBody),
            v.findViewById(R.id.dpDistanceBox), v.findViewById(R.id.dpLoading), v.findViewById(R.id.dpValue),
            v.findViewById(R.id.dpSlider), v.findViewById(R.id.dpHint),
        )
        pv.slider.setLabelFormatter { it.roundToInt().toString() }
        pv.slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) pv.value.text = value.roundToInt().toString()
        }
        pv.slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) { dpTouching = true }
            override fun onStopTrackingTouch(slider: Slider) {
                dpTouching = false
                writeDistance(slider.value.roundToInt())
            }
        })
        dpWritten = null; dpConfirmed = null; dpReadFailed = false; dpReading = false

        val d = AlertDialog.Builder(this)
            .setView(v)
            .setNegativeButton("Fechar", null)
            .setPositiveButton("Parear", null) // texto/ação definidos em renderPresenceDialog
            .create()
        d.setOnShowListener {
            // listener próprio para o modal não fechar ao parear/desparear
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { onPresenceDialogAction() }
            renderPresenceDialog()
        }
        d.setOnDismissListener { presenceDialog = null; dpViews = null; dpTouching = false }
        presenceDialog = d
        dpViews = pv
        if (prefs.presenceOn) requestDistance()
        ensurePresenceWatch() // presença já ativa de antes: liga a vigilância de proximidade
        d.show()
    }

    private fun onPresenceDialogAction() {
        if (prefs.presenceOn) {
            presenceDialog?.dismiss() // desparear fecha o modal na hora
            deactivatePresence()
            return
        } else {
            activatePresence()
            if (prefs.presenceOn) requestDistance()
        }
        renderPresenceDialog()
    }

    private fun requestDistance() {
        if (dpReading) return // já tem uma leitura em andamento
        val c = MotoHub.controller ?: return
        if (!MotoHub.sessionOk) return
        // marca ANTES de enviar: o envio gera log → redesenho, que não pode pedir de novo
        dpReading = true
        dpReadFailed = false
        dpReadAt = SystemClock.elapsedRealtime()
        dpSeqAtRequest = MotoHub.distanceReadSeq
        if (c.readConfig(Protocol.CMD_DISTANCE_READ, "ler distância (20 32)")) {
            ui.postDelayed({ renderPresenceDialog() }, 4_100)
        } else {
            dpReading = false
            dpReadFailed = true
        }
    }

    private fun writeDistance(value: Int) {
        val v = value.coerceIn(0, Protocol.DISTANCE_MAX)
        val c = MotoHub.controller
        if (c == null || !MotoHub.sessionOk) {
            Toast.makeText(this, "Espere a moto conectar para ajustar a distância.", Toast.LENGTH_LONG).show()
            renderPresenceDialog()
            return
        }
        if (!c.sendConfig(Protocol.CMD_DISTANCE, v, "distância $v (20 33)")) return
        dpWritten = v
        dpConfirmed = null
        // relê para confirmar que a moto gravou (e validar que 20 32 é mesmo a distância)
        ui.postDelayed({ requestDistance() }, 600)
        renderPresenceDialog()
    }

    private fun renderPresenceDialog() {
        val pv = dpViews ?: return
        val d = presenceDialog ?: return
        val on = prefs.presenceOn
        val bonding = BondManager.state(this) == BluetoothDevice.BOND_BONDING

        // leitura da distância: chegou resposta ou estourou o tempo?
        if (dpReading) {
            if (MotoHub.distanceReadSeq != dpSeqAtRequest) {
                dpReading = false
                dpWritten?.let { dpConfirmed = MotoHub.distance == it }
            } else if (SystemClock.elapsedRealtime() - dpReadAt > 4_000) {
                dpReading = false
                dpReadFailed = true
                if (dpWritten != null) dpConfirmed = false
            }
        }

        pv.icon.imageTintList = ColorStateList.valueOf(if (on) cPrimary else cTextSecondary)
        pv.status.text = when {
            bonding -> "Pareando o Bluetooth…"
            on -> "Ativo"
            else -> "Desativado"
        }
        pv.status.setTextColor(if (on) cPrimary else cTextSecondary)
        pv.body.text = if (on)
            "A moto destrava e libera ligar sozinha quando você chega perto com o celular."
        else
            "Ative para a moto destravar e liberar ligar sozinha quando você chegar perto com o celular. " +
                "O Android vai pedir para parear o Bluetooth: é só aceitar."
        pv.box.visibility = if (on) View.VISIBLE else View.GONE

        d.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            text = if (on) "Desparear" else "Parear"
            isEnabled = !bonding
        }

        // abriu o modal antes de conectar (ou acabou de ativar): lê assim que der
        // (postado, nunca direto: enviar dentro do redesenho causava recursão)
        if (on && MotoHub.sessionOk && MotoHub.distance == null && !dpReading && !dpReadFailed) {
            ui.post { if (dpViews != null) requestDistance() }
        }

        val dist = MotoHub.distance
        pv.loading.visibility = if (dpReading) View.VISIBLE else View.GONE
        if (!dpTouching) {
            if (dist != null) pv.slider.value = dist.coerceIn(0, Protocol.DISTANCE_MAX).toFloat()
            pv.value.text = dist?.toString() ?: "—"
        }
        pv.slider.isEnabled = MotoHub.sessionOk && !dpReading && (dist != null || dpReadFailed)
        pv.hint.text = when {
            !MotoHub.sessionOk -> "Conecte na moto para ajustar a distância."
            dpReading && dpWritten != null -> "Gravando na moto…"
            dpReading -> "Lendo a distância atual da moto…"
            dpConfirmed == true -> "Salvo na moto ✓"
            dpConfirmed == false -> "A moto não confirmou o valor. Tente de novo."
            dist == null && dpReadFailed -> "Não consegui ler o valor atual da moto. Você ainda pode ajustar."
            else -> "Até onde o celular pode estar para a moto liberar ligar e desligar pelo botão dela."
        }
        pv.hint.setTextColor(
            when (dpConfirmed) { true -> cPrimary; false -> cAlert; else -> cTextSecondary }
        )
    }

    private fun activatePresence() {
        if (!MotoHub.sessionOk) {
            Toast.makeText(this, "Espere a moto conectar para ativar a presença.", Toast.LENGTH_LONG).show()
            return
        }
        val c = MotoHub.controller ?: return
        c.sendConfig(Protocol.CMD_PRESENCE, 1, "presença on (20 31 01)")
        c.sendConfig(Protocol.CMD_PRESENCE2, 1, "presença (21 40 01)")
        prefs.presenceOn = true
        cdmAsked = false // nova ativação: pode pedir a autorização de novo se faltar
        if (!BondManager.isBonded(this)) {
            if (!BondManager.startBond(this)) {
                Toast.makeText(this, "Não consegui iniciar o pareamento Bluetooth.", Toast.LENGTH_LONG).show()
            }
            // a vigilância de proximidade é ligada quando o pareamento terminar (bondReceiver)
        } else {
            cdmAsked = false
            ensurePresenceWatch()
        }
        render()
    }

    override fun onDestroy() {
        MotoHub.removeListener(quitListener)
        presenceDialog?.dismiss()
        super.onDestroy()
    }

    /**
     * Desativa a presença: manda 20 31 00 e ESPERA a moto confirmar antes de desparear.
     * Desparear derruba a conexão na hora; antes, o comando não chegava e a moto seguia com a
     * presença ligada (destravando ao conectar). Sem confirmação, nada muda no app.
     */
    private fun deactivatePresence() {
        val c = MotoHub.controller
        if (c == null || !MotoHub.sessionOk) {
            Toast.makeText(this, "Conecte na moto para desativar: ela precisa confirmar.", Toast.LENGTH_LONG).show()
            return
        }
        val seq = MotoHub.presenceAckSeq
        if (!c.sendConfig(Protocol.CMD_PRESENCE, 0, "presença off (20 31 00)")) {
            Toast.makeText(this, "Não consegui enviar para a moto. Tente de novo.", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Desativando na moto…", Toast.LENGTH_SHORT).show()
        val deadline = SystemClock.elapsedRealtime() + 4_000
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                if (MotoHub.presenceAckSeq != seq) {
                    if (MotoHub.presenceAckOk) finishDeactivatePresence()
                    else Toast.makeText(this@MainActivity, "A moto recusou desativar a presença.", Toast.LENGTH_LONG).show()
                    return
                }
                if (SystemClock.elapsedRealtime() > deadline) {
                    Toast.makeText(
                        this@MainActivity,
                        "A moto não confirmou. Fique perto dela e tente de novo.",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                ui.postDelayed(this, 150)
            }
        }, 150)
    }

    /** A moto confirmou: agora sim marca desativada e desparea o Bluetooth. */
    private fun finishDeactivatePresence() {
        prefs.presenceOn = false
        MotoHub.addLog("Presença desativada (moto confirmou)")
        // o monitoramento automático continua, agora pelo alcance máximo do Bluetooth
        render()
        if (!BondManager.isBonded(this)) {
            Toast.makeText(this, "Presença desativada.", Toast.LENGTH_SHORT).show()
            return
        }
        val reason = BondManager.removeBond(this)
        if (reason.isNotEmpty()) {
            MotoHub.addLog("removeBond falhou: $reason")
            showForgetFallback(reason)
            return
        }
        // removeBond só pede a remoção; confere depois que o Android realmente esqueceu
        ui.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (BondManager.isBonded(this)) {
                MotoHub.addLog("removeBond aceito, mas o vínculo continua")
                showForgetFallback("o Android aceitou o pedido, mas o vínculo continua")
            } else {
                Toast.makeText(this, "Presença desativada e celular despareado.", Toast.LENGTH_SHORT).show()
            }
            render()
        }, 2_500)
    }

    /** Plano B: o Android não deixou o app desparear; leva o usuário direto ao "Esquecer". */
    private fun showForgetFallback(reason: String) {
        AlertDialog.Builder(this)
            .setTitle("Falta esquecer a moto no Bluetooth")
            .setMessage(
                "A presença foi desativada na moto, mas o Android não deixou o app remover o pareamento.\n\n" +
                    "Abra o Bluetooth, toque na engrenagem da moto (FRd_…) e escolha \"Desparear\" ou \"Esquecer\".\n\n" +
                    "Detalhe técnico: $reason"
            )
            .setPositiveButton("Abrir Bluetooth") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                } catch (_: Exception) {
                    Toast.makeText(this, "Não consegui abrir os ajustes de Bluetooth.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Agora não", null)
            .show()
    }

    // ------------------------------------------------------------------ animações

    private fun startPulse() {
        if (pulse != null) return
        val a = ObjectAnimator.ofPropertyValuesHolder(
            ivPairIcon,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.6f),
        )
        a.duration = 750
        a.repeatCount = ObjectAnimator.INFINITE
        a.repeatMode = ObjectAnimator.REVERSE
        a.interpolator = LinearInterpolator()
        a.start()
        pulse = a
    }

    private fun stopPulse() {
        pulse?.cancel()
        pulse = null
        ivPairIcon.scaleX = 1f; ivPairIcon.scaleY = 1f; ivPairIcon.alpha = 1f
    }

    private fun playSuccess() {
        ivCheck.scaleX = 0.3f; ivCheck.scaleY = 0.3f; ivCheck.alpha = 0f
        ivCheck.animate().scaleX(1f).scaleY(1f).alpha(1f)
            .setInterpolator(OvershootInterpolator()).setDuration(450).start()
        tvSuccess.alpha = 0f
        tvSuccess.animate().alpha(1f).setStartDelay(200).setDuration(300).start()
    }

    // ------------------------------------------------------------------ ajustes (mínimo/aviso/máximo)

    private fun saveSettings() {
        val min = etMin.text.toString().replace(',', '.').toFloatOrNull()
        val warn = etWarn.text.toString().replace(',', '.').toFloatOrNull()
        val max = etMax.text.toString().replace(',', '.').toFloatOrNull()
        val range = etRange.text.toString().trim().toIntOrNull()
        val err = when {
            min == null || warn == null || max == null -> "Valores inválidos"
            min >= max -> "O mínimo precisa ser menor que o máximo"
            warn < min || warn > max -> "O aviso precisa ficar entre o mínimo e o máximo"
            min < 40f || max > 90f -> "Valores fora da faixa de um pack 20S (40–90 V)"
            range == null || range < 10 || range > 300 -> "Autonomia precisa ficar entre 10 e 300 km"
            else -> null
        }
        if (err != null) { Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return }
        prefs.minV = min!!
        prefs.warnV = warn!!
        prefs.maxV = max!!
        prefs.fullRangeKm = range!!
        Toast.makeText(this, "Salvo", Toast.LENGTH_SHORT).show()
        render()
    }

    // ------------------------------------------------------------------ permissões

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            list += Manifest.permission.BLUETOOTH_CONNECT
            list += Manifest.permission.BLUETOOTH_SCAN
        } else {
            list += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        return list.toTypedArray()
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun hasBlePermissions(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            granted(Manifest.permission.ACCESS_FINE_LOCATION)
        }
}
