package com.rafael.moto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Formato dos quadros conferido com o log HCI do app oficial (11–12/12/2026).
 * Tokens e endereços aqui são FICTÍCIOS: os reais ficam fora do git.
 */
class ProtocolTest {

    private fun hx(s: String) = Protocol.parseHex(s)!!

    @Test fun loginIgualAoAppOficial() {
        assertArrayEquals(hx("a700000a10011122334400052825"), Protocol.login(hx("11223344")))
        assertArrayEquals(hx("a700000a1001deadbeef00052825"), Protocol.login(hx("deadbeef")))
    }

    @Test fun habilitaIgualAoAppOficial() {
        assertArrayEquals(hx("a700000710040100052825"), Protocol.enable())
    }

    @Test fun horaBigEndian() {
        // 6b1c7678 = 1797027448 (exemplo da especificação)
        assertArrayEquals(hx("a700000621306b1c7678"), Protocol.time(1797027448L))
    }

    @Test fun acoesIguaisAoAppOficial() {
        assertArrayEquals(hx("a7000003100201"), Protocol.action(Action.UNLOCK))
        assertArrayEquals(hx("a7000003100202"), Protocol.action(Action.LOCK))
        assertArrayEquals(hx("a7000003100203"), Protocol.action(Action.POWER_ON))
        assertArrayEquals(hx("a7000003100207"), Protocol.action(Action.SEAT))
        assertArrayEquals(hx("a7000003100208"), Protocol.action(Action.LOCATE))
    }

    @Test fun pareamentoIgualAoAppOficial() {
        // mesmo formato do pacote que a moto aceitou (token e extra fictícios)
        assertArrayEquals(
            hx("a700000e100011223344aabbccdd03465264"),
            Protocol.pair(hx("11223344"), hx("aabbccdd")),
        )
        val ok = Protocol.parseReply(hx("a7000003100000"))!!
        assertEquals(Protocol.CMD_PAIR, ok.cmd)
        assertTrue(ok.ok)
    }

    @Test fun respostas() {
        val ok = Protocol.parseReply(hx("a7000003100100"))!!
        assertEquals(Protocol.CMD_LOGIN, ok.cmd)
        assertTrue(ok.ok)

        val acao = Protocol.parseReply(hx("a7000003100200"))!!
        assertEquals(Protocol.CMD_ACTION, acao.cmd)
        assertTrue(acao.ok)

        val valor = Protocol.parseReply(hx("a70000042010012c"))!! // leitura de config, não é "OK"
        assertEquals(0x2010, valor.cmd)
        assertFalse(valor.ok)

        assertNull(Protocol.parseReply(hx("02010000")))
        assertNull(Protocol.parseReply(hx("a70000")))
    }

    @Test fun feb3EstadoTensaoRssi() {
        val travada = Protocol.parseStatus(hx("01000002d10000000000c40000"))!!
        assertEquals(LockState.LOCKED, travada.state)
        assertEquals(72.1, travada.volts, 1e-9)
        assertEquals(-60, travada.rssi)

        val destravada = Protocol.parseStatus(hx("00000002d30000000000be0000"))!!
        assertEquals(LockState.UNLOCKED, destravada.state)
        assertEquals(72.3, destravada.volts, 1e-9)

        val ligada = Protocol.parseStatus(hx("02000002d00000000000c60000"))!!
        assertEquals(LockState.ON, ligada.state)

        // teste do notebook (08/12): byte 10 = 0 -> sem RSSI
        val notebook = Protocol.parseStatus(hx("02000002d40000000000000000"))!!
        assertEquals(72.4, notebook.volts, 1e-9)
        assertNull(notebook.rssi)
        assertFalse(notebook.silent)

        // byte 0 é bitfield: 05 = travada (0x01) + silencioso (0x04)
        val silenciosa = Protocol.parseStatus(hx("05000002d10000000000d70000"))!!
        assertEquals(LockState.LOCKED, silenciosa.state)
        assertTrue(silenciosa.silent)
        assertFalse(travada.silent)
    }

    @Test fun manufacturerData() {
        val normal = Protocol.parseMfr(hx("0002112233445566"))!!
        assertFalse(normal.pairMode)
        assertEquals("11:22:33:44:55:66", normal.normalAddress)

        val pair = Protocol.parseMfr(hx("2002112233445566"))!!
        assertTrue(pair.pairMode)
        assertEquals("11:22:33:44:55:66", pair.normalAddress) // mesmo em modo pair, devolve o endereço normal
    }

    @Test fun parseHex() {
        assertNotNull(Protocol.parseHex("de ad BE ef"))
        assertEquals(3, Protocol.parseHex("deadbe")!!.size) // válido, mas o app exige 4 bytes
        assertNull(Protocol.parseHex("zz"))
        assertNull(Protocol.parseHex("abc"))
    }
}

class BatteryMonitorTest {

    private fun feed(m: BatteryMonitor, fromS: Int, toS: Int, v: (Int) -> Double): MutableList<BatteryLevel> {
        val changes = mutableListOf<BatteryLevel>()
        for (t in fromS..toS step 2) m.add(t * 1000L, v(t))?.let { changes += it }
        return changes
    }

    // aviso = 73.1 V (20% de 71..81.5)
    @Test fun naoDecideAntesDe20s() {
        val m = BatteryMonitor(73.1)
        assertTrue(feed(m, 0, 18) { 78.0 }.isEmpty())
        assertEquals(BatteryLevel.UNKNOWN, m.level)
        assertEquals(listOf(BatteryLevel.OK), feed(m, 20, 20) { 78.0 })
    }

    @Test fun afundamentoNaAceleracaoNaoDisparaAlerta() {
        val m = BatteryMonitor(73.1)
        feed(m, 0, 30) { 76.0 }
        // acelerando: cai para 70 V por 20 s, mas o máximo da janela segue em 76
        val changes = feed(m, 32, 50) { 70.0 }
        assertTrue(changes.isEmpty())
        assertEquals(BatteryLevel.OK, m.level)
    }

    @Test fun avisoComHisterese() {
        val m = BatteryMonitor(73.1)
        feed(m, 0, 30) { 76.0 }
        assertEquals(BatteryLevel.OK, m.level)

        // repouso cai abaixo de 73.1 por mais de 45 s -> precisa carregar
        assertEquals(listOf(BatteryLevel.LOW), feed(m, 32, 90) { 72.5 })

        // sobe para 74 (acima do limite, mas abaixo de 73.1 + 2): continua LOW
        assertTrue(feed(m, 92, 150) { 74.0 }.isEmpty())
        assertEquals(BatteryLevel.LOW, m.level)

        // 76 (carregou, acima de 75.1) -> OK
        assertEquals(listOf(BatteryLevel.OK), feed(m, 152, 210) { 76.0 })
    }

    @Test fun reconexaoNaoRepeteAlerta() {
        val m = BatteryMonitor(73.1)
        feed(m, 0, 60) { 72.0 }
        assertEquals(BatteryLevel.LOW, m.level)
        assertTrue(feed(m, 360, 420) { 72.0 }.isEmpty())
        assertEquals(BatteryLevel.LOW, m.level)
    }

    @Test fun ignoraLeituraAbsurda() {
        val m = BatteryMonitor(73.1)
        assertNull(m.add(0, 0.0))
        assertNull(m.add(1000, 655.3))
    }

    @Test fun porcentagemEAutonomia() {
        // régua 71..81.5 V, 100 km
        assertEquals(0, BatteryMonitor.socPercent(71.0, 71.0, 81.5))
        assertEquals(100, BatteryMonitor.socPercent(81.5, 71.0, 81.5))
        assertEquals(50, BatteryMonitor.socPercent(76.25, 71.0, 81.5))
        assertEquals(0, BatteryMonitor.socPercent(60.0, 71.0, 81.5))   // abaixo do mínimo = 0
        assertEquals(100, BatteryMonitor.socPercent(90.0, 71.0, 81.5)) // acima do máximo = 100
        assertEquals(50, BatteryMonitor.rangeKm(76.25, 71.0, 81.5, 100.0))
        assertEquals(73.1, BatteryMonitor.defaultWarn(71.0, 81.5), 1e-9)
    }
}
