package com.rafael.moto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Notificação deslizada para o lado (ou botão "Fechar"): desliga o monitoramento.
 *
 * É um broadcast, e não um startService, porque o sistema sempre entrega broadcasts
 * vindos da notificação, mesmo com o app em segundo plano. A notificação só volta
 * quando o app é reaberto (MainActivity liga o monitoramento de novo).
 */
class QuitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_QUIT) return
        MotoHub.requestQuit() // fecha a tela, se estiver aberta
        val svc = MotoService.instance
        if (svc != null && PresenceWatcher.autoMode(context) && Prefs(context).presenceOn) {
            // Presença ATIVA: some agora e volta na próxima aproximação, sem desligar a conexão
            // (é ela que percebe a volta e deixa a moto destravar por presença).
            // Presença DESATIVADA: cai no encerramento completo abaixo — nada fica coletando.
            MotoHub.addLog("Fechado pela notificação: escondida até a próxima aproximação")
            svc.snooze()
            return
        }
        Prefs(context).monitorOn = false
        MotoHub.addLog("Fechado pela notificação")
        MotoService.stop(context) // desconecta da moto e remove a notificação
    }

    companion object {
        const val ACTION_QUIT = "com.rafael.moto.QUIT"
    }
}
