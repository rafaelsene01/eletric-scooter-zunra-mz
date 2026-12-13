package com.rafael.moto

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Busca em segundo plano da 2.1 (substituída): só recebe resultados antigos para cancelá-la. */
class ProximityScanReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val err = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, -1)
        if (err != -1) {
            MotoHub.error("Proximidade.busca", "Busca em segundo plano falhou (código $err)")
            return
        }
        val results: List<ScanResult>? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        }
        val best = results?.maxOfOrNull { it.rssi } ?: return
        PresenceWatcher.onScanRssi(context.applicationContext, best)
    }
}
