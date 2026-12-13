package com.rafael.moto

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

/**
 * Monitoramento só perto da moto (com o desbloqueio por presença ativo).
 *
 * O Android não deixa um app em segundo plano ligar sozinho um serviço com notificação.
 * O caminho oficial é o Companion Device Manager: o usuário autoriza uma vez, o SISTEMA
 * vigia a moto pelo Bluetooth e acorda o app (MotoPresenceService) quando ela aparece
 * ou some. Ao aparecer, liga o MotoService; ao sumir, desliga (notificação some junto).
 *
 * Android 13+ (API 33). Abaixo disso o app continua monitorando sempre, como antes.
 */
object PresenceWatcher {

    fun supported(): Boolean = Build.VERSION.SDK_INT >= 33

    private var associating = false

    // ------------------------------------------------------------------ associação (1x)

    @RequiresApi(33)
    private fun cdm(ctx: Context): CompanionDeviceManager? =
        ctx.getSystemService(CompanionDeviceManager::class.java)

    @RequiresApi(33)
    fun association(ctx: Context): AssociationInfo? {
        val addr = Prefs(ctx).address.trim()
        return try {
            cdm(ctx)?.myAssociations?.firstOrNull {
                it.deviceMacAddress?.toString().equals(addr, ignoreCase = true)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Garante a associação e liga a vigilância. Se ainda não houver associação, o sistema
     * mostra o diálogo de autorização: [onPending] recebe o IntentSender para a tela lançar.
     */
    @RequiresApi(33)
    fun ensure(act: Activity, onPending: (IntentSender) -> Unit) {
        val existing = association(act)
        if (existing != null) {
            startObserving(act.applicationContext, existing)
            return
        }
        if (associating) return
        val m = cdm(act) ?: return
        val addr = Prefs(act).address.trim().uppercase()
        val req = AssociationRequest.Builder()
            // a moto já está pareada no Bluetooth: o CDM a encontra na lista de pareados…
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(addr).build())
            // …ou pelo anúncio BLE dela
            .addDeviceFilter(
                BluetoothLeDeviceFilter.Builder()
                    .setScanFilter(ScanFilter.Builder().setDeviceAddress(addr).build())
                    .build()
            )
            .setSingleDevice(true)
            .build()
        associating = true
        MotoHub.addLog("Proximidade: pedindo autorização ao Android (CDM)")
        try {
            m.associate(req, act.mainExecutor, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) {
                    onPending(intentSender)
                }

                override fun onAssociationCreated(associationInfo: AssociationInfo) {
                    associating = false
                    MotoHub.addLog("Proximidade: autorizado (associação ${associationInfo.id})")
                    startObserving(act.applicationContext, associationInfo)
                }

                override fun onFailure(error: CharSequence?) {
                    associating = false
                    MotoHub.error("Proximidade.associar", "CDM recusou: ${error ?: "?"}")
                }
            })
        } catch (e: Exception) {
            associating = false
            MotoHub.error("Proximidade.associar", "Falha ao pedir a associação", e)
        }
    }

    /** Liga a vigilância de presença (persiste: o sistema mantém até mandarmos parar). */
    @RequiresApi(33)
    fun startObserving(ctx: Context, info: AssociationInfo) {
        val m = cdm(ctx) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 36) {
                m.startObservingDevicePresence(
                    ObservingDevicePresenceRequest.Builder().setAssociationId(info.id).build()
                )
            } else {
                @Suppress("DEPRECATION")
                m.startObservingDevicePresence(info.deviceMacAddress?.toString()?.uppercase() ?: return)
            }
            Prefs(ctx).presenceWatch = true
            MotoHub.addLog("Proximidade: vigiando a moto")
        } catch (e: Exception) {
            Prefs(ctx).presenceWatch = false
            MotoHub.error("Proximidade.vigiar", "Não deu para vigiar a presença", e)
        }
    }

    /** Para a vigilância (presença desativada). A associação fica, para não pedir de novo. */
    fun stopObserving(ctx: Context) {
        Prefs(ctx).presenceWatch = false
        if (Build.VERSION.SDK_INT < 33) return
        val info = association(ctx) ?: return
        val m = cdm(ctx) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 36) {
                m.stopObservingDevicePresence(
                    ObservingDevicePresenceRequest.Builder().setAssociationId(info.id).build()
                )
            } else {
                @Suppress("DEPRECATION")
                m.stopObservingDevicePresence(info.deviceMacAddress?.toString()?.uppercase() ?: return)
            }
            MotoHub.addLog("Proximidade: vigilância desligada")
        } catch (e: Exception) {
            MotoHub.error("Proximidade.parar", "Falha ao parar a vigilância", e)
        }
    }

    // ------------------------------------------------------------------ decisão: roda ou não

    /**
     * Monitoramento automático: a moto está autorizada no Android (associação no CDM).
     * Vale com a presença ativa (limite = distância de ativação) ou desativada (limite =
     * alcance máximo do Bluetooth).
     */
    fun autoMode(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return association(ctx) != null
    }

    /** Ao abrir o app: se a moto está autorizada, garante a vigilância ligada. */
    fun heal(ctx: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val info = association(ctx) ?: return
        startObserving(ctx, info) // idempotente
    }

    /**
     * Sinal mínimo (dBm) para contar como "perto".
     * - Presença ativa: sai da distância de ativação da moto (0 = mínima … 30 = máxima).
     *   A moto não informa como converte esse número; usamos uma régua linear de
     *   -70 dBm (0) a -95 dBm (30). Medido em 12/12: -65 dBm perto da moto, -97 longe.
     *   O quadro de diagnóstico mostra o sinal real para calibrar.
     * - Presença desativada: null = alcance máximo do Bluetooth (sem limite de sinal).
     */
    fun thresholdDbm(ctx: Context): Int? {
        val p = Prefs(ctx)
        if (!p.presenceOn) return null
        val d = (MotoHub.distance ?: p.presenceDistance).coerceIn(0, Protocol.DISTANCE_MAX)
        return (-70.0 - d * 25.0 / Protocol.DISTANCE_MAX).roundToInt()
    }

    /** Dentro do limite? (sem leitura ainda = considera dentro; histerese de 3 dB para sair) */
    fun withinRange(ctx: Context): Boolean {
        val limit = thresholdDbm(ctx) ?: return true
        val avg = MotoHub.rssiAvg() ?: return true
        return avg >= limit - 3
    }

    /** O sistema avisou que a moto apareceu (está ao alcance do Bluetooth). */
    fun onNear(ctx: Context) {
        MotoHub.motoNearby = true
        MotoHub.addLog("Proximidade: moto ao alcance do Bluetooth")
        if (!autoMode(ctx)) return
        // fechado pelo usuário (notificação deslizada / Fechar): só religa ao abrir o app
        if (!Prefs(ctx).monitorOn) {
            MotoHub.addLog("Moto ao alcance, mas o app foi fechado: não religa")
            return
        }
        if (MotoService.instance == null) {
            // serviço tinha sido encerrado (ex.: pelo sistema): religa; a avaliação esconde
            // a notificação de novo se o sinal estiver fraco
            MotoHub.addLog("Monitoramento ligado: moto ao alcance")
            Prefs(ctx).monitorOn = true
            try {
                MotoService.start(ctx)
            } catch (e: Exception) {
                MotoHub.error("Proximidade.iniciar", "O Android não deixou iniciar o monitoramento", e)
            }
        } else {
            evaluate(ctx)
        }
    }

    /** O sistema avisou que a moto sumiu (fora do alcance do Bluetooth). */
    fun onFar(ctx: Context) {
        MotoHub.motoNearby = false
        MotoHub.addLog("Proximidade: moto fora do alcance")
        evaluate(ctx)
    }

    /**
     * Decide se a notificação aparece. Mostra com a tela aberta, nos primeiros 30 s
     * (carência para conectar) ou conectado com o sinal dentro do limite. Fora disso só
     * esconde: o serviço continua com a conexão pendente e mostra de novo quando você volta.
     * Chamado a cada leitura de sinal (5 s), ao abrir/sair da tela, quando a conexão cai,
     * nos avisos do sistema e a cada 30 s.
     */
    fun evaluate(ctx: Context) {
        val svc = MotoService.instance ?: return
        if (MotoHub.uiVisible) svc.clearSnooze()
        if (!autoMode(ctx)) { svc.setVisible(true); return }
        val grace = SystemClock.elapsedRealtime() - MotoHub.serviceStartedAt < 30_000
        val inRange = MotoHub.sessionOk && withinRange(ctx)
        val show = MotoHub.uiVisible || grace || inRange
        if (svc.isForeground && !show) {
            val limit = thresholdDbm(ctx)
            MotoHub.addLog(
                "Escondendo: " + when {
                    !MotoHub.sessionOk -> "sem conexão com a moto"
                    else -> "sinal ${MotoHub.rssiAvg()} dBm abaixo do limite $limit dBm"
                }
            )
        } else if (!svc.isForeground && show) {
            MotoHub.addLog("Mostrando: sinal ${MotoHub.rssiAvg()} dBm, conectado=${MotoHub.sessionOk}")
        }
        svc.setVisible(show)
    }

    // ------------------------------------------------------------------ busca antiga (limpeza)

    // A 2.1 usava uma busca em segundo plano para perceber a volta. Com a presença ativa a
    // moto não anuncia (só aceita conexão do celular pareado), então ela nunca ouvia nada.
    // Hoje quem percebe a volta é a conexão pendente do serviço; isto só desfaz registros
    // antigos dessa busca.

    private const val ACTION_SCAN = "com.rafael.moto.PROXIMITY_SCAN"

    private fun scanIntent(ctx: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, ProximityScanReceiver::class.java).setAction(ACTION_SCAN), flags,
        )
    }

    @SuppressLint("MissingPermission")
    fun stopScan(ctx: Context) {
        val scanner = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        try {
            scanner.stopScan(scanIntent(ctx))
        } catch (_: Exception) {
        }
    }

    /** Resultado de uma busca antiga ainda registrada: só cancela. */
    fun onScanRssi(ctx: Context, @Suppress("UNUSED_PARAMETER") rssi: Int) {
        stopScan(ctx)
    }
}
