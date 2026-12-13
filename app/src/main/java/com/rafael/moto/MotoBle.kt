package com.rafael.moto

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID

/**
 * Conexão BLE com a moto.
 *
 * Fluxo (APP_MOTO_ESPEC.md §4, §7, §9):
 * connectGatt(autoConnect) → descobrir serviços → indicação na FEB2 → sessão
 * (login, 10 04, hora) → ler FEB3 a cada [Prefs.pollMs]. Na queda, fecha o GATT
 * e abre outro com autoConnect (o Android reconecta quando a moto aparecer).
 *
 * Todos os eventos são entregues na thread principal.
 * As permissões (BLUETOOTH_CONNECT) são pedidas pela tela antes de iniciar o serviço.
 */
@SuppressLint("MissingPermission")
class MotoBle(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        fun onConn(state: ConnState)
        fun onSession(ok: Boolean, msg: String)
        fun onStatus(s: Status)
        fun onReply(r: Protocol.Reply, raw: ByteArray)
        fun onLog(line: String)
        /** Erro: o serviço registra e manda relatório completo para o servidor de log. */
        fun onError(where: String, msg: String, t: Throwable? = null)
        /** Pareamento concluído: [token] foi registrado na moto e salvo. */
        fun onPaired(token: String)
        /** Força do sinal da conexão com a moto (dBm), lida a cada 5 s. */
        fun onRssi(rssi: Int) {}
    }

    private sealed class Op {
        class Write(val ch: BluetoothGattCharacteristic, val data: ByteArray) : Op()
        class Read(val ch: BluetoothGattCharacteristic) : Op()
        class Desc(val d: BluetoothGattDescriptor, val data: ByteArray) : Op()
        object Rssi : Op()
    }

    private val h = Handler(Looper.getMainLooper())
    private val prefs = Prefs(ctx)

    private var running = false
    private var gatt: BluetoothGatt? = null
    private var linkUp = false
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null

    private val queue = ArrayDeque<Op>()
    private var busy: Op? = null

    /**
     * NORMAL = conexão de uso; PAIR_WAIT = token recusado, procurando a moto em modo
     * pair (janela de ~10 s após ligar); PAIRING = conectado no endereço de pareamento.
     */
    private enum class Mode { NORMAL, PAIR_WAIT, PAIRING }
    private var mode = Mode.NORMAL
    private var pairScanning = false

    /** 0 = parada, 1 = esperando login, 2 = esperando 10 04, 3 = esperando hora, 4 = pronta. */
    private var sessionStep = 0
    val sessionReady: Boolean get() = sessionStep == 4

    // ------------------------------------------------------------------ ciclo de vida

    fun start() {
        if (running) return
        running = true
        connect()
    }

    fun stop() {
        running = false
        h.removeCallbacksAndMessages(null)
        stopPairScan()
        mode = Mode.NORMAL
        closeGatt()
        listener.onConn(ConnState.OFF)
    }

    private fun connect() {
        if (!running) return
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            listener.onLog("Bluetooth desligado; tento de novo em 10 s")
            listener.onConn(ConnState.WAITING)
            h.postDelayed({ connect() }, 10_000)
            return
        }
        val addr = prefs.address.trim().uppercase()
        if (!BluetoothAdapter.checkBluetoothAddress(addr) && prefs.autoPair) {
            // primeira vez: ainda não sabemos qual é a moto → pareamento descobre (modo pair)
            enterPairWait("primeira configuração: moto ainda não conhecida")
            return
        }
        if (!BluetoothAdapter.checkBluetoothAddress(addr)) {
            listener.onError("MotoBle.conectar", "Endereço inválido: '$addr'. Corrija nas configurações.")
            listener.onConn(ConnState.OFF)
            running = false
            return
        }
        try {
            val dev = adapter.getRemoteDevice(addr)
            listener.onConn(ConnState.WAITING)
            listener.onLog("Aguardando $addr (autoConnect)…")
            gatt = dev.connectGatt(ctx, true, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                listener.onError("MotoBle.conectar", "connectGatt devolveu null")
                retryLater("connectGatt devolveu null")
            }
        } catch (e: SecurityException) {
            listener.onError("MotoBle.conectar", "Sem permissão de Bluetooth", e)
            listener.onConn(ConnState.OFF)
            running = false
        }
    }

    private fun retryLater(why: String, delayMs: Long = 2_000) {
        listener.onLog("$why — nova tentativa em ${delayMs / 1000} s")
        closeGatt()
        if (running) {
            listener.onConn(ConnState.WAITING)
            h.postDelayed({ connect() }, delayMs)
        }
    }

    private fun closeGatt() {
        h.removeCallbacks(pollTask)
        h.removeCallbacks(rssiTask)
        h.removeCallbacks(opTimeout)
        h.removeCallbacks(sessionTimeout)
        queue.clear()
        busy = null
        linkUp = false
        sessionStep = 0
        cmdChar = null
        statusChar = null
        val g = gatt ?: return
        gatt = null
        try { g.disconnect() } catch (_: Exception) {}
        try { g.close() } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ callbacks GATT
    // Chegam em threads do binder; tudo é repassado para a thread principal.

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            h.post { handleConnState(g, status, newState) }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            h.post { handleServices(g, status) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            h.post { if (g === gatt) opDone("write", status) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            h.post { if (g === gatt) opDone("descriptor", status) }
        }

        // Android 13+
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            val v = value.copyOf()
            val u = c.uuid
            h.post { if (g === gatt) handleRead(u, v, status) }
        }

        // Android 12 ou anterior
        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val v = c.value?.copyOf() ?: ByteArray(0)
            val u = c.uuid
            h.post { if (g === gatt) handleRead(u, v, status) }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            h.post {
                if (g === gatt) {
                    opDone("rssi", status)
                    if (status == BluetoothGatt.GATT_SUCCESS) listener.onRssi(rssi)
                }
            }
        }

        // Android 13+
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val v = value.copyOf()
            val u = c.uuid
            h.post { if (g === gatt) handleIndication(u, v) }
        }

        // Android 12 ou anterior
        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value?.copyOf() ?: ByteArray(0)
            val u = c.uuid
            h.post { if (g === gatt) handleIndication(u, v) }
        }
    }

    private fun handleConnState(g: BluetoothGatt, status: Int, newState: Int) {
        if (g !== gatt) { // GATT antigo: só libera
            try { g.close() } catch (_: Exception) {}
            return
        }
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            linkUp = true
            listener.onLog("Conectado em ${g.device.address}")
            if (mode == Mode.NORMAL) listener.onConn(ConnState.CONNECTED)
            // pequena pausa antes da descoberta ajuda em alguns aparelhos
            h.postDelayed({ if (gatt === g && linkUp) g.discoverServices() }, 400)
        } else if (mode == Mode.PAIRING) {
            closeGatt()
            pairRetry("A conexão de pareamento caiu (status=$status)")
        } else {
            listener.onLog("Desconectado (status=$status)")
            // 0 = normal, 8 = timeout (moto desligou/saiu de alcance), 19 = moto encerrou, 22 = nós encerramos
            if (status !in setOf(0, 8, 19, 22)) {
                listener.onError("MotoBle.conexao", "Conexão caiu com status GATT $status (sessão=${sessionStep})")
            }
            listener.onSession(false, "")
            retryLater("Conexão caiu")
        }
    }

    private fun handleServices(g: BluetoothGatt, status: Int) {
        if (g !== gatt) return
        val s = g.getService(Uuids.SERVICE)
        if (status != BluetoothGatt.GATT_SUCCESS || s == null) {
            listener.onError("MotoBle.servicos", "Serviço FEB0 não encontrado (status=$status) — é a moto certa? Serviços: " +
                g.services.joinToString { it.uuid.toString().substring(4, 8) })
            g.disconnect()
            return
        }
        val cmd = s.getCharacteristic(Uuids.CMD)
        val resp = s.getCharacteristic(Uuids.RESP)
        val st = s.getCharacteristic(Uuids.STATUS)
        val cccd = resp?.getDescriptor(Uuids.CCCD)
        if (cmd == null || resp == null || st == null || cccd == null) {
            listener.onError("MotoBle.servicos", "Características incompletas: FEB1=${cmd != null} FEB2=${resp != null} FEB3=${st != null} CCCD=${cccd != null}")
            g.disconnect()
            return
        }
        cmdChar = cmd
        statusChar = st

        // O app oficial ativa INDICAÇÃO na FEB2 (02 00). Notificação só se não houver indicação.
        g.setCharacteristicNotification(resp, true)
        val useIndication = (resp.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        val value = if (useIndication) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        enqueue(Op.Desc(cccd, value))

        if (mode == Mode.PAIRING) {
            // Igual ao app oficial: sem login, manda o 10 00 direto.
            pairAttempt = 0
            if (!sendPairAttempt()) {
                listener.onError("MotoBle.parear", "Sem par token/extra válido para parear")
                exitPairMode()
            }
            return
        }

        enqueue(Op.Read(st))       // primeira leitura já
        startSession()
        h.removeCallbacks(pollTask)
        h.postDelayed(pollTask, pollInterval())
        h.removeCallbacks(rssiTask)
        h.postDelayed(rssiTask, 2_000)
    }

    // ------------------------------------------------------------------ sessão

    private fun startSession() {
        val token = Protocol.parseHex(prefs.tokenHex)
        if (token == null || token.size != 4) {
            listener.onSession(false, "Ainda sem token: pareando com a moto")
            listener.onError("MotoBle.sessao", "Sem token válido: iniciando o pareamento")
            if (prefs.autoPair) h.post { enterPairWait("sem token") }
            return
        }
        sessionStep = 1
        send(Protocol.login(token), "login")
        h.removeCallbacks(sessionTimeout)
        h.postDelayed(sessionTimeout, 8_000)
    }

    private val sessionTimeout = Runnable {
        if (sessionStep in 1..3) {
            listener.onError("MotoBle.sessao", "Sessão sem resposta da moto no passo $sessionStep (1=login, 2=10 04, 3=hora)")
            listener.onSession(false, "A moto não respondeu à sessão")
            sessionStep = 0
        }
    }

    private fun handleIndication(uuid: UUID, v: ByteArray) {
        listener.onLog("RX ${Protocol.hex(v)}")
        if (uuid != Uuids.RESP) return
        val r = Protocol.parseReply(v) ?: return
        if (r.cmd == Protocol.CMD_PAIR && mode == Mode.PAIRING) {
            h.removeCallbacks(pairConnectTimeout)
            if (r.ok) finishPairing() else pairRejected(Protocol.hex(v))
            return
        }
        when {
            r.cmd == Protocol.CMD_LOGIN && sessionStep == 1 ->
                if (r.ok) {
                    sessionStep = 2
                    send(Protocol.enable(), "habilita controle")
                } else {
                    sessionStep = 0
                    h.removeCallbacks(sessionTimeout)
                    listener.onSession(false, "Login recusado — o token mudou? (app oficial repareou?)")
                    listener.onError("MotoBle.sessao", "Login recusado: ${Protocol.hex(v)}")
                    if (prefs.autoPair) h.post { enterPairWait("login recusado") }
                }

            r.cmd == Protocol.CMD_ENABLE && sessionStep == 2 ->
                if (r.ok) {
                    sessionStep = 3
                    send(Protocol.time(Protocol.localEpochSeconds()), "hora (local)")
                } else {
                    sessionStep = 0
                    h.removeCallbacks(sessionTimeout)
                    listener.onSession(false, "A moto recusou o 10 04")
                    listener.onError("MotoBle.sessao", "10 04 recusado: ${Protocol.hex(v)}")
                }

            r.cmd == Protocol.CMD_TIME && sessionStep == 3 -> {
                h.removeCallbacks(sessionTimeout)
                if (r.ok) {
                    sessionStep = 4
                    listener.onSession(true, "Sessão aberta")
                } else {
                    sessionStep = 0
                    listener.onSession(false, "A moto recusou a hora (21 30)")
                    listener.onError("MotoBle.sessao", "21 30 recusado: ${Protocol.hex(v)}")
                }
            }

            else -> listener.onReply(r, v)
        }
    }

    /** Ação de controle. Só com a sessão aberta. */
    fun sendAction(a: Action): Boolean {
        if (!sessionReady) {
            listener.onError("MotoBle.acao", "${a.label}: sessão não está aberta")
            return false
        }
        return send(Protocol.action(a), a.label)
    }

    /** Escreve um comando de configuração de 1 byte (ex.: 20 31, 21 40, 20 33). */
    fun sendConfig(cmd: Int, value: Int, label: String): Boolean {
        if (!sessionReady) {
            listener.onError("MotoBle.config", "$label: sessão não está aberta")
            return false
        }
        return send(Protocol.frame(cmd, byteArrayOf(value.toByte())), label)
    }

    /** Lê uma configuração (comando sem dados, ex.: 20 32). A resposta chega em onReply. */
    fun readConfig(cmd: Int, label: String): Boolean {
        if (!sessionReady) {
            listener.onError("MotoBle.config", "$label: sessão não está aberta")
            return false
        }
        return send(Protocol.frame(cmd), label)
    }

    private fun send(data: ByteArray, label: String): Boolean {
        val c = cmdChar
        if (gatt == null || c == null) {
            listener.onError("MotoBle.enviar", "$label: sem conexão (cmdChar=${c != null})")
            return false
        }
        listener.onLog("TX ${Protocol.hex(data)}  ($label)")
        enqueue(Op.Write(c, data))
        return true
    }

    // ------------------------------------------------------------------ pareamento

    /** Pedido manual (botão "Parear agora"). */
    fun startPairing() {
        if (!running) return
        enterPairWait("pedido pelo usuário")
    }

    /** Cancela a espera/tentativa de pareamento e volta à conexão normal. */
    fun cancelPairing() {
        if (mode == Mode.NORMAL) return
        listener.onLog("Pareamento cancelado")
        mode = Mode.NORMAL
        exitPairMode()
    }

    val pairingActive: Boolean get() = mode != Mode.NORMAL

    // ---- par token/extra e moto descoberta

    private var pairAttempt = 0
    private var pairUsedToken = ""
    /** Endereço normal da moto achada em modo pair (quando ainda não conhecíamos a moto). */
    private var discoveredAddress: String? = null

    private fun addressKnown(): Boolean =
        BluetoothAdapter.checkBluetoothAddress(prefs.address.trim().uppercase())

    /** 1º o par desta instalação (aleatório); 2º, se houver, o do local.properties (plano B). */
    private fun pairCandidates(): List<Pair<String, String>> {
        val list = mutableListOf(prefs.installPair())
        if (Protocol.pairConfigured()) {
            val cfg = Protocol.PAIR_TOKEN to Protocol.PAIR_EXTRA
            if (cfg != list[0]) list += cfg
        }
        return list
    }

    private fun sendPairAttempt(): Boolean {
        val c = pairCandidates().getOrNull(pairAttempt) ?: return false
        val token = Protocol.parseHex(c.first)
        val extra = Protocol.parseHex(c.second)
        if (token == null || token.size != 4 || extra == null || extra.size != 4) return false
        pairUsedToken = c.first
        val qual = if (pairAttempt == 0) "par desta instalação" else "par do local.properties"
        send(Protocol.pair(token, extra), "parear ($qual)")
        h.removeCallbacks(pairConnectTimeout)
        h.postDelayed(pairConnectTimeout, 20_000)
        return true
    }

    private fun enterPairWait(reason: String) {
        if (!running || mode == Mode.PAIRING) return
        discoveredAddress = null
        listener.onLog("Pareamento ($reason): esperando a moto entrar em modo pair (desligue e ligue a moto)")
        h.removeCallbacksAndMessages(null)
        stopPairScan()
        closeGatt()
        mode = Mode.PAIR_WAIT
        listener.onSession(false, "")
        listener.onConn(ConnState.PAIR_WAIT)
        startPairScan()
        h.postDelayed(pairWaitTimeout, 10 * 60_000L)
    }

    private val pairWaitTimeout = Runnable {
        if (mode == Mode.PAIR_WAIT) {
            listener.onError("MotoBle.parear", "Não vi a moto em modo pair em 10 min; volto à conexão normal")
            exitPairMode()
        }
    }

    private fun startPairScan() {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            listener.onError("MotoBle.parear", "Não deu para procurar o modo pair (Bluetooth desligado)")
            exitPairMode()
            return
        }
        // Manufacturer 0x3200 = 20 02 <ID> em modo pair. Com filtro, o Android continua
        // procurando com a tela apagada.
        val id = Protocol.parseHex(prefs.address.replace(":", ""))
        val filter = if (addressKnown() && id != null && id.size == 6) {
            // só a NOSSA moto
            ScanFilter.Builder().setManufacturerData(Protocol.MFR_ID, byteArrayOf(0x20, 0x02) + id).build()
        } else {
            // moto ainda desconhecida: qualquer uma em modo pair (a que acabou de ser religada)
            listener.onLog("Procurando qualquer moto em modo pair (primeira configuração)")
            ScanFilter.Builder().setManufacturerData(
                Protocol.MFR_ID, byteArrayOf(0x20, 0x02), byteArrayOf(0xFF.toByte(), 0xFF.toByte()),
            ).build()
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(listOf(filter), settings, pairScanCallback)
            pairScanning = true
        } catch (e: Exception) {
            listener.onError("MotoBle.parear", "Falha ao iniciar a busca do modo pair", e)
            exitPairMode()
        }
    }

    private fun stopPairScan() {
        if (!pairScanning) return
        pairScanning = false
        try {
            ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(pairScanCallback)
        } catch (_: Exception) {
        }
    }

    private val pairScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val info = Protocol.parseMfr(result.scanRecord?.getManufacturerSpecificData(Protocol.MFR_ID))
            val dev = result.device
            h.post {
                if (info == null || !info.pairMode) return@post
                if (addressKnown()) {
                    if (info.normalAddress.equals(prefs.address.trim(), ignoreCase = true)) onPairAdvertising(dev)
                } else if (mode == Mode.PAIR_WAIT) {
                    discoveredAddress = info.normalAddress
                    listener.onLog("Moto encontrada em modo pair: ${info.normalAddress}")
                    onPairAdvertising(dev)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            h.post {
                pairScanning = false
                listener.onError("MotoBle.parear", "Busca do modo pair falhou (erro $errorCode)")
                exitPairMode()
            }
        }
    }

    private fun onPairAdvertising(dev: BluetoothDevice) {
        if (mode != Mode.PAIR_WAIT) return
        stopPairScan()
        h.removeCallbacks(pairWaitTimeout)
        mode = Mode.PAIRING
        listener.onConn(ConnState.PAIRING)
        listener.onLog("Moto em modo pair (${dev.address}): conectando para parear…")
        try {
            gatt = dev.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            listener.onError("MotoBle.parear", "Sem permissão para conectar", e)
            exitPairMode()
            return
        }
        h.postDelayed(pairConnectTimeout, 20_000)
    }

    private val pairConnectTimeout = Runnable {
        if (mode == Mode.PAIRING) {
            closeGatt()
            pairRetry("Pareamento sem resposta em 20 s")
        }
    }

    /** Falha transitória: volta a esperar a próxima janela de modo pair. */
    private fun pairRetry(why: String) {
        h.removeCallbacks(pairConnectTimeout)
        listener.onError("MotoBle.parear", "$why — desligue e ligue a moto de novo")
        mode = Mode.NORMAL
        enterPairWait("nova tentativa")
    }

    /** A moto respondeu erro ao 10 00: não insiste (evita loop). */
    private fun pairRejected(raw: String) {
        if (pairAttempt + 1 < pairCandidates().size) {
            listener.onError("MotoBle.parear", "A moto recusou o par desta instalação ($raw); tentando o do local.properties")
            pairAttempt++
            if (sendPairAttempt()) return
        }
        listener.onError("MotoBle.parear", "A moto RECUSOU o pareamento: $raw")
        listener.onSession(false, "A moto recusou o pareamento — veja o log")
        exitPairMode()
    }

    private fun finishPairing() {
        prefs.tokenHex = pairUsedToken
        discoveredAddress?.let { prefs.address = it.uppercase() }
        val qual = if (pairAttempt == 0) "par desta instalação" else "par do local.properties"
        listener.onLog("Pareado com o $qual! Token registrado na moto e salvo" +
            (discoveredAddress?.let { " · moto $it" } ?: ""))
        discoveredAddress = null
        listener.onPaired(pairUsedToken)
        exitPairMode()
    }

    /** Volta à conexão normal (com o token salvo). */
    private fun exitPairMode() {
        stopPairScan()
        h.removeCallbacks(pairWaitTimeout)
        h.removeCallbacks(pairConnectTimeout)
        closeGatt()
        mode = Mode.NORMAL
        if (running) h.postDelayed({ connect() }, 1_500)
    }

    // ------------------------------------------------------------------ leitura periódica da FEB3

    private fun pollInterval(): Long = prefs.pollMs.coerceIn(500, 60_000).toLong()

    private val pollTask = object : Runnable {
        override fun run() {
            val c = statusChar
            if (gatt != null && linkUp && c != null) {
                // não empilha leituras se a fila estiver atrasada
                if (queue.none { it is Op.Read } && busy !is Op.Read) enqueue(Op.Read(c))
                h.postDelayed(this, pollInterval())
            }
        }
    }

    /** Sinal da conexão a cada 5 s (distância de ativação / alcance). */
    private val rssiTask = object : Runnable {
        override fun run() {
            if (gatt != null && linkUp) {
                if (queue.none { it is Op.Rssi } && busy !is Op.Rssi) enqueue(Op.Rssi)
                h.postDelayed(this, 5_000)
            }
        }
    }

    private fun handleRead(uuid: UUID, v: ByteArray, status: Int) {
        opDone("read", status)
        if (status != BluetoothGatt.GATT_SUCCESS || uuid != Uuids.STATUS) return
        val s = Protocol.parseStatus(v) ?: return
        listener.onStatus(s)
    }

    // ------------------------------------------------------------------ fila GATT (uma operação por vez)

    private fun enqueue(op: Op) {
        queue.addLast(op)
        next()
    }

    private fun next() {
        if (busy != null) return
        val g = gatt
        if (g == null || !linkUp) { queue.clear(); return }
        val op = queue.removeFirstOrNull() ?: return
        busy = op
        val started = try {
            when (op) {
                is Op.Write -> writeChar(g, op.ch, op.data)
                is Op.Read -> g.readCharacteristic(op.ch)
                is Op.Desc -> writeDesc(g, op.d, op.data)
                is Op.Rssi -> g.readRemoteRssi()
            }
        } catch (e: Exception) {
            listener.onError("MotoBle.gatt", "Exceção ao iniciar ${op.javaClass.simpleName}", e)
            false
        }
        if (!started) {
            listener.onError("MotoBle.gatt", "Operação GATT não iniciou (${op.javaClass.simpleName}, fila=${queue.size})")
            busy = null
            h.post { next() }
            return
        }
        h.postDelayed(opTimeout, 5_000)
    }

    private val opTimeout = Runnable {
        listener.onError("MotoBle.gatt", "Timeout de operação GATT (${busy?.javaClass?.simpleName}, fila=${queue.size})")
        busy = null
        next()
    }

    private fun opDone(kind: String, status: Int) {
        h.removeCallbacks(opTimeout)
        if (status != BluetoothGatt.GATT_SUCCESS) listener.onError("MotoBle.gatt", "GATT $kind falhou com status=$status")
        busy = null
        next()
    }

    private fun writeChar(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            legacyWriteChar(g, c, data)
        }

    private fun writeDesc(g: BluetoothGatt, d: BluetoothGattDescriptor, data: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, data) == BluetoothStatusCodes.SUCCESS
        } else {
            legacyWriteDesc(g, d, data)
        }

    @Suppress("DEPRECATION")
    private fun legacyWriteChar(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        c.value = data
        return g.writeCharacteristic(c)
    }

    @Suppress("DEPRECATION")
    private fun legacyWriteDesc(g: BluetoothGatt, d: BluetoothGattDescriptor, data: ByteArray): Boolean {
        d.value = data
        return g.writeDescriptor(d)
    }
}
