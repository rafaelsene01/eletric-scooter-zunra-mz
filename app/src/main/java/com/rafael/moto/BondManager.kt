package com.rafael.moto

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context

/**
 * Desbloqueio por presença = o bonding (pareamento de verdade) do Android com a moto.
 *
 * Quando o celular está "bonded", a moto reconhece o dono por perto e, por conta
 * própria, libera a partida pelo botão dela e destrava ao aproximar (e trava sozinha
 * depois de ~10 s parada). Nada disso é comando do app: basta criar o vínculo.
 *
 * - Ativar  → createBond() (o sistema mostra o diálogo de pareamento; é só aceitar).
 * - Desativar → removeBond() (API oculta via reflection; mostra um loading e pronto).
 */
object BondManager {

    @SuppressLint("MissingPermission")
    fun device(ctx: Context): BluetoothDevice? {
        val addr = Prefs(ctx).address.trim().uppercase()
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(addr)) return null
        return try {
            adapter.getRemoteDevice(addr)
        } catch (_: Exception) {
            null
        }
    }

    /** BOND_NONE (10), BOND_BONDING (11) ou BOND_BONDED (12). */
    @SuppressLint("MissingPermission")
    fun state(ctx: Context): Int =
        try {
            device(ctx)?.bondState ?: BluetoothDevice.BOND_NONE
        } catch (_: SecurityException) {
            BluetoothDevice.BOND_NONE
        }

    fun isBonded(ctx: Context): Boolean = state(ctx) == BluetoothDevice.BOND_BONDED

    /** Inicia o bonding. A moto é BLE, então tenta forçar TRANSPORT_LE. */
    @SuppressLint("MissingPermission")
    fun startBond(ctx: Context): Boolean {
        val dev = device(ctx) ?: return false
        return try {
            // createBond(int transport) é oculto; TRANSPORT_LE = 2. Cai no público se faltar.
            try {
                val m = dev.javaClass.getMethod("createBond", Int::class.javaPrimitiveType)
                m.invoke(dev, 2) as Boolean
            } catch (_: NoSuchMethodException) {
                dev.createBond()
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Remove o vínculo (removeBond é API oculta). Retorna "" em sucesso, ou o motivo da falha. */
    @SuppressLint("MissingPermission")
    fun removeBond(ctx: Context): String {
        val dev = device(ctx) ?: return "dispositivo não encontrado"
        return try {
            val m = dev.javaClass.getMethod("removeBond")
            val r = m.invoke(dev) as Boolean
            if (r) "" else "removeBond() retornou false"
        } catch (e: Exception) {
            "${e.javaClass.simpleName}: ${e.cause?.message ?: e.message ?: "bloqueado"}"
        }
    }
}
