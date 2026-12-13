package com.rafael.moto

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import androidx.annotation.RequiresApi

/**
 * Chamado pelo SISTEMA (Companion Device Manager) quando a moto aparece ou some.
 * O app não precisa estar aberto: o Android acorda o processo só para isso.
 */
@RequiresApi(33)
class MotoPresenceService : CompanionDeviceService() {

    // Android 16+ (API 36): eventos separados de anúncio BLE e de conexão Bluetooth.
    private var bleSeen = false
    private var btConnected = false

    @RequiresApi(36)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        val wasNear = bleSeen || btConnected
        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED -> bleSeen = true
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> bleSeen = false
            DevicePresenceEvent.EVENT_BT_CONNECTED -> btConnected = true
            DevicePresenceEvent.EVENT_BT_DISCONNECTED -> btConnected = false
            else -> return
        }
        val near = bleSeen || btConnected
        if (near && !wasNear) PresenceWatcher.onNear(applicationContext)
        else if (!near && wasNear) PresenceWatcher.onFar(applicationContext)
    }

    // Android 13–15: aparece / some (o sistema já junta anúncio BLE e conexão).
    @Deprecated("Substituído por onDevicePresenceEvent no Android 16+")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        PresenceWatcher.onNear(applicationContext)
    }

    @Deprecated("Substituído por onDevicePresenceEvent no Android 16+")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        PresenceWatcher.onFar(applicationContext)
    }
}
