package com.rafael.moto

import android.content.Context

/** Configurações persistentes (SharedPreferences). */
class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("moto", Context.MODE_PRIVATE)

    var address: String
        get() = sp.getString(K_ADDRESS, DEFAULT_ADDRESS) ?: DEFAULT_ADDRESS
        set(v) = sp.edit().putString(K_ADDRESS, v).apply()

    /** Token de 4 bytes em hex. NÃO publicar o código/APK com o token. */
    var tokenHex: String
        get() = sp.getString(K_TOKEN, DEFAULT_TOKEN) ?: DEFAULT_TOKEN
        set(v) = sp.edit().putString(K_TOKEN, v).apply()

    /**
     * Par (token, extra) DESTA instalação, gerado aleatoriamente uma vez e usado ao parear.
     * O app oficial também gera um par novo a cada pareamento (5 pares diferentes aceitos
     * pela moto nos logs, sem relação entre token e extra), então funciona com qualquer moto.
     */
    fun installPair(): Pair<String, String> {
        val t = sp.getString(K_PAIR_TOKEN, null)
        val e = sp.getString(K_PAIR_EXTRA, null)
        if (t != null && e != null) return t to e
        val rnd = java.security.SecureRandom()
        fun hex4(): String = ByteArray(4).also { rnd.nextBytes(it) }
            .joinToString("") { String.format(java.util.Locale.ROOT, "%02x", it.toInt() and 0xFF) }
        val nt = hex4()
        val ne = hex4()
        sp.edit().putString(K_PAIR_TOKEN, nt).putString(K_PAIR_EXTRA, ne).apply()
        return nt to ne
    }

    /** Tensão de bateria vazia (0%). */
    var minV: Float
        get() = sp.getFloat(K_MIN, 72.9f)
        set(v) = sp.edit().putFloat(K_MIN, v).apply()

    /** Tensão de bateria cheia (100%). */
    var maxV: Float
        get() = sp.getFloat(K_MAX, 81.0f)
        set(v) = sp.edit().putFloat(K_MAX, v).apply()

    /** Aviso "precisa carregar": abaixo disso. */
    var warnV: Float
        get() = sp.getFloat(K_WARN, 74.0f)
        set(v) = sp.edit().putFloat(K_WARN, v).apply()

    /** Autonomia total com carga cheia (km). */
    var fullRangeKm: Int
        get() = sp.getInt(K_RANGE, 80)
        set(v) = sp.edit().putInt(K_RANGE, v).apply()

    /** Intervalo de leitura da FEB3 (o app oficial usa ~1 s). */
    var pollMs: Int
        get() = sp.getInt(K_POLL, 2000)
        set(v) = sp.edit().putInt(K_POLL, v).apply()

    /** Desbloqueio por presença ligado pelo usuário (comando 20 31 na moto). */
    var presenceOn: Boolean
        get() = sp.getBoolean(K_PRESENCE, false)
        set(v) = sp.edit().putBoolean(K_PRESENCE, v).apply()

    /** Último estado conhecido do modo silencioso (a moto não reporta; seguimos local). */
    var silentOn: Boolean
        get() = sp.getBoolean(K_SILENT, false)
        set(v) = sp.edit().putBoolean(K_SILENT, v).apply()

    /** Se o login for recusado, espera o modo pair e pareia sozinho. */
    var autoPair: Boolean
        get() = sp.getBoolean(K_AUTOPAIR, true)
        set(v) = sp.edit().putBoolean(K_AUTOPAIR, v).apply()

    /** Tema: 0 = automático (sistema), 1 = claro, 2 = escuro. Padrão: claro. */
    var themeMode: Int
        get() = sp.getInt(K_THEME, 1)
        set(v) = sp.edit().putInt(K_THEME, v).apply()

    /** Última distância de ativação conhecida (0..30), lida/gravada na moto. */
    var presenceDistance: Int
        get() = sp.getInt(K_PRESENCE_DIST, 20)
        set(v) = sp.edit().putInt(K_PRESENCE_DIST, v).apply()

    /** Vigilância de proximidade (Companion Device Manager) ligada e funcionando. */
    var presenceWatch: Boolean
        get() = sp.getBoolean(K_PRESENCE_WATCH, false)
        set(v) = sp.edit().putBoolean(K_PRESENCE_WATCH, v).apply()

    /** O usuário deixou o monitor ligado (religa ao abrir o app). */
    var monitorOn: Boolean
        get() = sp.getBoolean(K_MONITOR, false)
        set(v) = sp.edit().putBoolean(K_MONITOR, v).apply()

    companion object {
        /**
         * Endereço BLE do MODO NORMAL da moto (o de modo pair é outro). Vem do
         * local.properties (moto.address), fora do git.
         */
        val DEFAULT_ADDRESS: String = BuildConfig.MOTO_ADDRESS.trim().uppercase()

        /** Token de login padrão: o mesmo do pareamento (local.properties, fora do git). */
        val DEFAULT_TOKEN: String = BuildConfig.MOTO_TOKEN.trim().lowercase()

        private const val K_ADDRESS = "address"
        private const val K_TOKEN = "token"
        private const val K_PAIR_TOKEN = "installPairToken"
        private const val K_PAIR_EXTRA = "installPairExtra"
        private const val K_WARN = "warnV"
        private const val K_MIN = "minV"
        private const val K_MAX = "maxV"
        private const val K_RANGE = "fullRangeKm"
        private const val K_POLL = "pollMs"
        private const val K_MONITOR = "monitorOn"
        private const val K_AUTOPAIR = "autoPair"
        private const val K_SILENT = "silentOn"
        private const val K_PRESENCE = "presenceOn"
        private const val K_THEME = "themeMode"
        private const val K_PRESENCE_WATCH = "presenceWatch"
        private const val K_PRESENCE_DIST = "presenceDistance"
    }
}
