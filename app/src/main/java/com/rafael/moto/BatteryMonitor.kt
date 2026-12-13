package com.rafael.moto

import kotlin.math.roundToInt

enum class BatteryLevel(val label: String) {
    UNKNOWN("—"),
    OK("OK"),
    LOW("Precisa carregar"),
}

/**
 * Alerta e estimativa de carga por tensão (ver APP_MOTO_ESPEC.md §8).
 *
 * - "Tensão de repouso" = MÁXIMO da janela (padrão 45 s): o afundamento na
 *   aceleração não derruba a leitura nem dispara alarme falso.
 * - Só decide com a janela cobrindo pelo menos [minSpanMs].
 * - Alerta único: abaixo de [warnV] = "precisa carregar". Histerese para não ficar
 *   piscando: só volta a OK [hysteresisV] acima do limite.
 * - Porcentagem e autonomia saem de uma régua linear entre mínimo (0%) e máximo (100%).
 *
 * Sem dependências do Android: testável na JVM (ver src/test).
 */
class BatteryMonitor(
    var warnV: Double,
    private val windowMs: Long = 45_000,
    private val minSpanMs: Long = 20_000,
    private val hysteresisV: Double = 2.0,
) {
    private val samples = ArrayDeque<Pair<Long, Double>>()

    var level: BatteryLevel = BatteryLevel.UNKNOWN
        private set

    /** Tensão de repouso estimada (null até a janela ter [minSpanMs]). */
    var restVolts: Double? = null
        private set

    /** Adiciona uma leitura. Retorna o novo nível quando ele muda; senão null. */
    fun add(tMs: Long, volts: Double): BatteryLevel? {
        if (volts < 30.0 || volts > 110.0) return null // leitura absurda: ignora

        val last = samples.lastOrNull()
        if (last != null && (tMs - last.first > windowMs || tMs < last.first)) samples.clear()

        samples.addLast(tMs to volts)
        while (tMs - samples.first().first > windowMs) samples.removeFirst()
        if (tMs - samples.first().first < minSpanMs) return null

        val rest = samples.maxOf { it.second }
        restVolts = rest
        val next = classify(rest)
        if (next == level) return null
        level = next
        return next
    }

    private fun classify(v: Double): BatteryLevel = when (level) {
        BatteryLevel.UNKNOWN, BatteryLevel.OK -> if (v < warnV) BatteryLevel.LOW else BatteryLevel.OK
        BatteryLevel.LOW -> if (v >= warnV + hysteresisV) BatteryLevel.OK else BatteryLevel.LOW
    }

    fun reset() {
        samples.clear()
        level = BatteryLevel.UNKNOWN
        restVolts = null
    }

    companion object {
        /** Fração de carga (0..1) por régua linear entre mínimo e máximo. */
        fun soc(volts: Double, minV: Double, maxV: Double): Double =
            if (maxV <= minV) 0.0 else ((volts - minV) / (maxV - minV)).coerceIn(0.0, 1.0)

        /** Porcentagem de carga (0..100). */
        fun socPercent(volts: Double, minV: Double, maxV: Double): Int =
            (soc(volts, minV, maxV) * 100).roundToInt()

        /** Autonomia estimada em km, dada a autonomia total com carga cheia. */
        fun rangeKm(volts: Double, minV: Double, maxV: Double, fullRangeKm: Double): Int =
            (soc(volts, minV, maxV) * fullRangeKm).roundToInt()

        /** Aviso padrão: 20% acima do mínimo (em volts). */
        fun defaultWarn(minV: Double, maxV: Double): Double = minV + 0.20 * (maxV - minV)
    }
}
