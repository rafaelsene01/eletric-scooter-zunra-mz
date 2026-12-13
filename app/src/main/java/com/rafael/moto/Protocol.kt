package com.rafael.moto

import java.util.Locale
import java.util.UUID

/** UUIDs do serviço proprietário FEB0 (ver APP_MOTO_ESPEC.md §3). */
object Uuids {
    val SERVICE: UUID = uuid16(0xFEB0)
    val CMD: UUID = uuid16(0xFEB1)      // escrita de comandos
    val RESP: UUID = uuid16(0xFEB2)     // respostas (indicação)
    val STATUS: UUID = uuid16(0xFEB3)   // estado + tensão (leitura)
    val CCCD: UUID = uuid16(0x2902)

    fun uuid16(v: Int): UUID =
        UUID.fromString(String.format(Locale.ROOT, "0000%04x-0000-1000-8000-00805f9b34fb", v))
}

/** Byte 0 da FEB3. */
enum class LockState(val code: Int, val label: String) {
    UNLOCKED(0x00, "Destravada"),
    LOCKED(0x01, "Travada"),
    ON(0x02, "Ligada"),
    UNKNOWN(-1, "Desconhecido");

    companion object {
        fun of(code: Int): LockState = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/**
 * Ações mapeadas a partir do app oficial (§6). Só entram aqui códigos que o app
 * oficial envia ao apertar um botão conhecido. NÃO adicionar códigos "de teste".
 */
enum class Action(val code: Int, val label: String, val expected: LockState?) {
    UNLOCK(0x01, "Destravar", LockState.UNLOCKED),
    LOCK(0x02, "Travar", LockState.LOCKED),
    POWER_ON(0x03, "Ligar", LockState.ON),
    SILENT_ON(0x05, "Silencioso ligado", null),
    SILENT_OFF(0x06, "Silencioso desligado", null),
    SEAT(0x07, "Abrir banco", null),
    LOCATE(0x08, "Localizar", null),
}

/** Leitura da FEB3. */
class Status(
    val state: LockState,
    val rawState: Int,
    /** Bit 0x04 do byte 0: modo silencioso (independente da trava). */
    val silent: Boolean,
    val volts: Double,
    /** Byte 10 com sinal; hipótese: RSSI do celular medido pelo módulo. null se 0. */
    val rssi: Int?,
    val raw: ByteArray,
)

object Protocol {
    const val CMD_PAIR = 0x1000     // pareamento: registra o token (só em modo pair)
    const val CMD_LOGIN = 0x1001
    const val CMD_ACTION = 0x1002
    const val CMD_ENABLE = 0x1004
    const val CMD_TIME = 0x2130

    // Desbloqueio por presença (observado no app oficial, respostas OK):
    const val CMD_PRESENCE = 0x2031   // 01 = ativar, 00 = desativar
    const val CMD_PRESENCE2 = 0x2140  // 01 junto ao ativar
    const val CMD_DISTANCE = 0x2033   // 00 (mínimo) a 0x1e=30 (máximo)
    const val DISTANCE_MAX = 0x1e

    // Leituras (app oficial, 12/12 20:59): comando par = ler o ímpar correspondente.
    // Resposta: a7 00 00 03 <cmd> <valor>. Hipótese pelo padrão; a distância é conferida
    // relendo depois de gravar.
    const val CMD_PRESENCE_READ = 0x2030  // → 00/01
    const val CMD_DISTANCE_READ = 0x2032  // → 00..1e (a moto respondeu 0x14 = 20)

    /** Sufixo constante visto em todos os logins e no 10 04. */
    private val SUFFIX = byteArrayOf(0x00, 0x05, 0x28, 0x25)

    /** a7 00 <LEN 2 bytes BE> <CMD 2 bytes> <dados>, LEN = 2 + dados. */
    fun frame(cmd: Int, data: ByteArray = ByteArray(0)): ByteArray {
        val len = 2 + data.size
        val head = byteArrayOf(
            0xA7.toByte(), 0x00,
            ((len shr 8) and 0xFF).toByte(), (len and 0xFF).toByte(),
            ((cmd shr 8) and 0xFF).toByte(), (cmd and 0xFF).toByte(),
        )
        return head + data
    }

    fun login(token: ByteArray): ByteArray {
        require(token.size == 4) { "token precisa ter 4 bytes" }
        return frame(CMD_LOGIN, token + SUFFIX)
    }

    fun enable(): ByteArray = frame(CMD_ENABLE, byteArrayOf(0x01) + SUFFIX)

    /**
     * A moto não tem fuso horário: o app oficial manda a hora LOCAL do celular como se
     * fosse UTC (log 12/12 20:58:12 → enviou 20:58:12). Mandar o epoch UTC real deixava
     * o relógio da moto adiantado 3 h (horário de Brasília).
     */
    fun localEpochSeconds(nowMs: Long = System.currentTimeMillis()): Long =
        (nowMs + java.util.TimeZone.getDefault().getOffset(nowMs)) / 1000

    fun time(unixSeconds: Long): ByteArray = frame(
        CMD_TIME,
        byteArrayOf(
            ((unixSeconds shr 24) and 0xFF).toInt().toByte(),
            ((unixSeconds shr 16) and 0xFF).toInt().toByte(),
            ((unixSeconds shr 8) and 0xFF).toInt().toByte(),
            (unixSeconds and 0xFF).toInt().toByte(),
        ),
    )

    fun action(a: Action): ByteArray = frame(CMD_ACTION, byteArrayOf(a.code.toByte()))

    /**
     * Par TOKEN+EXTRA usado no pareamento (10 00) e depois no login (10 01).
     * NÃO fica no código: vem do local.properties (moto.token / moto.pairExtra), que não
     * vai para o git. Quem tiver o token consegue comandar a moto (inclusive destravar).
     * O significado dos 4 bytes EXTRA é desconhecido: use um par que a sua moto já aceitou
     * (capturado do app oficial — ver README).
     */
    val PAIR_TOKEN: String get() = BuildConfig.MOTO_TOKEN.trim().lowercase()
    val PAIR_EXTRA: String get() = BuildConfig.MOTO_PAIR_EXTRA.trim().lowercase()

    /** Token e EXTRA configurados (4 bytes hex cada)? */
    fun pairConfigured(): Boolean =
        parseHex(PAIR_TOKEN)?.size == 4 && parseHex(PAIR_EXTRA)?.size == 4

    /** a7 00 00 0e 10 00 <TOKEN 4> <EXTRA 4> 03 'F' 'R' 'd' — só funciona em modo pair. */
    fun pair(token: ByteArray, extra: ByteArray): ByteArray {
        require(token.size == 4 && extra.size == 4) { "token e extra precisam ter 4 bytes" }
        return frame(CMD_PAIR, token + extra + byteArrayOf(0x03, 0x46, 0x52, 0x64))
    }

    /** Resposta pela FEB2. ok = um único byte 00 depois do comando. */
    class Reply(val cmd: Int, val data: ByteArray) {
        val ok: Boolean get() = data.size == 1 && data[0].toInt() == 0
    }

    fun parseReply(b: ByteArray): Reply? {
        if (b.size < 6 || u8(b[0]) != 0xA7) return null
        val len = (u8(b[2]) shl 8) or u8(b[3])
        if (len < 2 || b.size < 4 + len) return null
        val cmd = (u8(b[4]) shl 8) or u8(b[5])
        return Reply(cmd, b.copyOfRange(6, 4 + len))
    }

    /** FEB3: [0]=estado, [3..4]=tensão BE/10, [10]=int8 (RSSI?). */
    fun parseStatus(b: ByteArray): Status? {
        if (b.size < 5) return null
        val st = u8(b[0])
        val volts = ((u8(b[3]) shl 8) or u8(b[4])) / 10.0
        val rssi = if (b.size > 10 && b[10].toInt() != 0) b[10].toInt() else null // Byte.toInt() mantém o sinal
        // byte 0 é bitfield: bits baixos (0x03) = trava/ligada; bit 0x04 = silencioso.
        return Status(LockState.of(st and 0x03), st, (st and 0x04) != 0, volts, rssi, b.copyOf())
    }

    // ---- advertising ----

    /** Company ID do manufacturer data: bytes "00 32" no ar = 0x3200 (little-endian). */
    const val MFR_ID = 0x3200

    /** data = <modo 00|20> 02 <ID 6 bytes = endereço do modo normal>. */
    class AdvInfo(val pairMode: Boolean, val normalAddress: String)

    fun parseMfr(data: ByteArray?): AdvInfo? {
        if (data == null || data.size < 8) return null
        val addr = (2 until 8).joinToString(":") { String.format(Locale.ROOT, "%02X", u8(data[it])) }
        return AdvInfo(pairMode = (u8(data[0]) == 0x20), normalAddress = addr)
    }

    // ---- utilidades ----

    fun u8(b: Byte): Int = b.toInt() and 0xFF

    fun hex(b: ByteArray): String = b.joinToString("") { String.format(Locale.ROOT, "%02x", u8(it)) }

    fun parseHex(s: String): ByteArray? {
        val c = s.filter { !it.isWhitespace() && it != ':' }
        if (c.isEmpty() || c.length % 2 != 0) return null
        if (!c.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return ByteArray(c.length / 2) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
