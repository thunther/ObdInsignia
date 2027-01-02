package es.nando.obdinsignia

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class ObdTimeoutException(message: String) : IOException(message)

/**
 * Conexión Bluetooth clásica (SPP) con un adaptador ELM327 / vLinker.
 */
class ObdConnection(private val device: BluetoothDevice) {

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var currentHeader: String? = null

    @SuppressLint("MissingPermission")
    fun connect() {
        var s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            s.connect()
        } catch (e: IOException) {
            try { s.close() } catch (ignored: IOException) { }
            // Alternativa que necesitan algunas pantallas chinas / adaptadores
            s = try {
                device.javaClass
                    .getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(device, 1) as BluetoothSocket
            } catch (reflectError: Exception) {
                throw e
            }
            s.connect()
        }
        socket = s
        input = s.inputStream
        output = s.outputStream
    }

    /** Lo que se sabe del adaptador tras conectar (para la base de datos de adaptadores). */
    var elmVersion = ""        // «ELM327 v1.5», «ELM327 v2.2»…
        private set
    var deviceDesc = ""        // AT@1: descripción que pone el fabricante
        private set
    var stnId = ""             // STI: solo los chips STN (vLinker, OBDLink…); los clones dicen «?»
        private set
    var protocolNum = ""       // ATDPN sin la «A» de automático: «6» = CAN 11 bits 500 kbps
        private set
    var initAttempt = 0        // en qué intento se encontró el protocolo (1 = a la primera)
        private set
    var vtId = ""              // VTI: solo los vLinker («vLinker MC v2.2.92»)
        private set

    /**
     * Cómo se escribe en la pantalla del cuadro (DIC) de los Opel:
     *  - VLINKER: comandos VT propios del vLinker, copiados de OPL Monitor y probados en el coche.
     *  - STN: comandos STN estándar (OBDLink MX+/EX y otros chips STN con MS-CAN). En prueba:
     *    si el adaptador rechaza algún comando se marca como no compatible para esta conexión.
     *  - NONE: ELM327 y clones, que no pueden cambiar de bus por software.
     */
    enum class DicMode { NONE, VLINKER, STN }

    /** El chip STN rechazó algún comando del cuadro: no se vuelve a intentar en esta conexión. */
    @Volatile var dicUnsupported = false
        private set

    val dicMode: DicMode get() = when {
        vtId.contains("vLinker", ignoreCase = true) -> DicMode.VLINKER
        stnId.contains("STN", ignoreCase = true) && !dicUnsupported -> DicMode.STN
        else -> DicMode.NONE
    }

    val canWriteDic get() = dicMode != DicMode.NONE

    /** Tras escribir en el cuadro el adaptador queda filtrando solo el motor (7E8): hay que reiniciarlo para otros módulos. */
    private var dicDirty = false

    /**
     * Configura el ELM327 y devuelve la descripción del protocolo detectado.
     * [preferredProtocol]: el que funcionó la última vez con este adaptador, se prueba primero.
     */
    fun initialize(preferredProtocol: String? = null, onStep: (String) -> Unit = {}): String {
        val atz = send("ATZ", 4000)
        elmVersion = Regex("""ELM327\s*v?[0-9.]+""", RegexOption.IGNORE_CASE).find(atz)?.value ?: atz.trim().take(30)
        Thread.sleep(500)
        for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1")) {
            send(cmd)
        }
        deviceDesc = infoQuery("AT@1")
        stnId = infoQuery("STI")
        vtId = if (stnId.isNotEmpty()) infoQuery("VTI") else ""
        dicDirty = false
        dicUnsupported = false
        // Primero la búsqueda automática. Algunos ELM327 baratos se quedan «SEARCHING...» sin contestar
        // o dicen UNABLE TO CONNECT a la primera: entonces se prueban a mano los protocolos CAN
        // (el 6, CAN 11 bits a 500 kbps, es el de casi todos los coches desde 2008) y otra vez el automático.
        var last = ""
        val attempts = (if (preferredProtocol != null && preferredProtocol != "0") listOf(preferredProtocol to 5000L) else emptyList()) +
            listOf("0" to 12000L, "6" to 5000L, "8" to 5000L, "7" to 5000L, "9" to 5000L, "0" to 15000L)
        for ((i, attempt) in attempts.withIndex()) {
            val (proto, timeout) = attempt
            if (i > 0) onStep("Buscando el protocolo del coche (intento ${i + 1} de ${attempts.size})…")
            try {
                send("ATSP$proto")
                last = send("0100", timeout)
                if (ObdParser.dataBytes(last, "0100") != null) {
                    currentHeader = null
                    initAttempt = i + 1
                    protocolNum = infoQuery("ATDPN").removePrefix("A").take(2)
                    return send("ATDP")
                }
            } catch (e: ObdTimeoutException) {
                last = "sin respuesta"
                abortSearch()
            }
        }
        throw IOException("La centralita no responde ($last). ¿Está el contacto puesto? " +
            "Si es un ELM327 barato, desenchúfalo del coche, vuelve a enchufarlo y conecta de nuevo.")
    }

    // ---------------------------------------------------------------- Textos en el cuadro (DIC), solo vLinker
    // Secuencia copiada de un registro Bluetooth de OPL Monitor con un vLinker MC en el Insignia (22/12/2026):
    // se cambia al bus de confort MS-CAN con identificadores de 29 bits (STP 64), se avisa al cuadro (0x10AC0080) y se le manda
    // el texto por ISO-TP a 0x10B24080 («02 01 02 02 00» + texto con saltos CR LF). Responde desde 0x10B26060.

    /** Escribe [text] (líneas separadas por \r\n) en la pantalla central del cuadro. */
    @Synchronized
    fun dicText(text: String, chime: Boolean = false, maxBytes: Int = DIC_MAX_BYTES): Boolean {
        // El cuadro admite 64 bytes en total: 5 de cabecera + 59 de texto (probado el 27/12/2026:
        // 59 se ve, 60 y 67 dejan el recuadro en blanco). Por eso el máximo es DIC_MAX_BYTES.
        val bytes = text.toByteArray(Charsets.ISO_8859_1).take(maxBytes)
        val payload = "0201020200" + bytes.joinToString("") { String.format("%02X", it.toInt() and 0xFF) }
        return when (dicMode) {
            DicMode.VLINKER -> dicTextVlinker(payload, chime)
            DicMode.STN -> dicTextStn(payload, chime)
            DicMode.NONE -> false
        }
    }

    /**
     * Misma secuencia con comandos STN genéricos (sin probar todavía en un coche):
     * STP 64 = MS-CAN 29 bits, STPBR 95238 = velocidad del bus de confort de Opel,
     * STFAP = filtro de recepción, STCFCPA = control de flujo ISO-TP.
     */
    private fun dicTextStn(payload: String, chime: Boolean): Boolean {
        var ok = false
        try {
            dicCmd("AT CAF0")
            dicCmd("STPC")
            dicCmd("STP 64")
            dicCmd("STPBR 95238")
            dicCmd("STPO")
            dicCmd("STFAC")
            dicCmd("STFAP 10B26060,1FFFFF00")
            dicCmd("STCFCPC")
            dicCmd("STCFCPA 10B24080,10B26060")
            dicCmd("AT SH 10AC0080")
            send("00010200000000 0")
            dicCmd("AT CAF1")
            dicCmd("AT SH 10B24080")
            send("$payload 0", 3000)
            if (chime) {
                dicCmd("AT CAF0")
                dicCmd("AT SH 10400080")
                send("040C02FFFF 0")
            }
            ok = true
        } catch (e: IOException) {
            if (e !is ObdTimeoutException) dicUnsupported = true   // rechazó un comando («?»)
        } finally {
            // Vuelta al motor: se quitan filtros y control de flujo y se recupera el protocolo de siempre
            for (cmd in listOf("STPC", "STFAC", "STCFCPC", "AT CAF1", "ATSP" + protocolNum.ifEmpty { "0" })) sendQuiet(cmd)
            clearFilterCmd = null
            currentHeader = null
        }
        return ok
    }

    private fun dicTextVlinker(payload: String, chime: Boolean): Boolean {
        return try {
            dicBus()
            dicCmd("VTSET_FM 10B26060,1FFFFF00")
            dicCmd("VT SDST 1A")
            dicCmd("VT SET_CAN_FC 30 00 00, 1, 10B24080")
            dicCmd("STCFCPA 10B24080, 10B26060")
            dicCmd("VT SET_HD 10AC0080")
            send("00010200000000 0")
            dicCmd("AT CAF1")
            // OJO: aquí no se vuelve a poner ATCAF0 (el texto va por ISO-TP). Con CAF0 el cuadro
            // abría el recuadro pero sin texto (probado en el coche el 22/12/2026)
            dicBus(caf0 = false)
            dicCmd("VT SET_HD 10B24080")
            send("$payload 0", 3000)
            if (chime) {
                // Pitido del cuadro (comprobado en el coche): OPL Monitor pita al empezar, al 25 % y al terminar
                dicCmd("AT CAF0")
                dicCmd("VT SET_HD 10400080")
                send("040C02FFFF 0")
            }
            true
        } catch (e: IOException) {
            false
        } finally {
            restoreAfterDic()
        }
    }

    private fun dicCmd(cmd: String) {
        val r = send(cmd)
        if (r.contains("?")) throw IOException("El adaptador no admite $cmd")
    }

    private fun dicBus(caf0: Boolean = true) {
        if (caf0) dicCmd("AT CAF0")
        dicCmd("STPC")
        dicCmd("ST P 64")
        dicCmd("STPO")
    }

    /** Vuelve al bus del motor como hace OPL Monitor (solo escucha 7E8). */
    private fun restoreAfterDic() {
        try {
            for (cmd in listOf("AT CAF0", "STPC", "ST P 33", "STPO", "VTSET_FM 7E8,5FF",
                    "VT SET_CAN_FC 30 00 00, 1, 7E0", "STCFCPA 7E0, 7E8", "AT CAF1")) sendQuiet(cmd)
        } catch (ignored: IOException) { }
        currentHeader = null
        dicDirty = true
    }

    /** Reinicio completo del adaptador para leer otros módulos después de escribir en el cuadro. */
    private fun resetAfterDic() {
        dicDirty = false
        try {
            send("ATZ", 4000)
            Thread.sleep(500)
            for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1")) sendQuiet(cmd)
            sendQuiet("ATSP" + protocolNum.ifEmpty { "0" })
            send("0100", 10000)
        } catch (ignored: IOException) { }
        clearFilterCmd = null
        currentHeader = null
    }

    /** Pregunta informativa: vacío si el adaptador no la entiende. */
    private fun infoQuery(cmd: String): String = try {
        send(cmd).trim().takeUnless { it.isEmpty() || it.contains("?") || it.uppercase() == "OK" }?.take(40) ?: ""
    } catch (e: ObdTimeoutException) {
        ""
    }

    /** Corta una búsqueda de protocolo en curso: cualquier carácter la para («STOPPED»). */
    private fun abortSearch() {
        val out = output ?: return
        val inp = input ?: return
        try {
            out.write("\r".toByteArray(Charsets.US_ASCII))
            out.flush()
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline) {
                if (inp.available() > 0) {
                    if (inp.read() == '>'.code) break
                } else Thread.sleep(10)
            }
        } catch (ignored: IOException) { }
    }

    /** Envía un comando OBD a la cabecera indicada y devuelve los bytes de datos (A, B, C…). */
    @Synchronized
    fun query(header: String, command: String, timeoutMs: Long = 2000): IntArray? {
        setHeader(header)
        val raw = send(command, timeoutMs)
        return ObdParser.dataBytes(raw, command)
    }

    /**
     * Respuesta en texto tal cual (para el perfil de OBDb: NO DATA = no hay centralita, 7F = está pero no
     * tiene ese dato). "" si no contesta a tiempo.
     */
    @Synchronized
    fun queryText(header: String, command: String, timeoutMs: Long = 800): String = try {
        setHeader(header)
        send(command, timeoutMs)
    } catch (e: ObdTimeoutException) {
        ""
    }

    /** Hasta 6 PID del modo 01 en una sola petición (lectura rápida). null = respuesta que no se entiende. */
    @Synchronized
    fun queryMulti(header: String, pids: List<Int>, timeoutMs: Long = 3000): Map<Int, IntArray>? {
        if (!isCan) return emptyMap()   // varios PID por petición: solo CAN
        setHeader(header)
        val raw = send("01" + pids.joinToString("") { String.format("%02X", it) }, timeoutMs)
        return ObdParser.multiPid(raw, pids)
    }

    @Synchronized
    fun readVoltage(): Double? = try {
        Regex("""\d+(\.\d+)?""").find(send("ATRV"))?.value?.toDouble()
    } catch (e: ObdTimeoutException) {
        null
    }

    /** Comando libre desde la consola. */
    @Synchronized
    fun sendRaw(command: String): String {
        val r = send(command, 5000)
        if (command.startsWith("AT")) currentHeader = null
        return r
    }

    /**
     * CAN (protocolos 6–9 y A–C). En K-line (3, 4, 5: ISO 9141 / KWP2000) y J1850 (1, 2) la cabecera
     * por defecto del adaptador es la buena: un «ATSH7DF» dejaría al coche sin contestar
     * (visto con un Toyota Avensis T25 en ISO 9141, 28/12/2026).
     */
    val isCan: Boolean get() = protocolNum.isEmpty() || protocolNum.uppercase() in setOf("6", "7", "8", "9", "A", "B", "C")

    @Synchronized
    private fun setHeader(header: String) {
        if (!isCan) return
        if (dicDirty && header != "7E0" && header != "7DF") resetAfterDic()
        if (header != currentHeader) {
            send("ATSH$header")
            // Módulos GMLAN (cabecera 24x): la respuesta llega por 64x, hay que decirle al adaptador que la escuche
            val gm = Regex("24[0-9A-F]").matches(header)
            val wasGm = currentHeader?.let { Regex("24[0-9A-F]").matches(it) } ?: true
            if (gm) send("ATCRA6" + header.substring(1)) else if (wasGm) clearRxFilter()
            currentHeader = header
        }
    }

    @Synchronized
    fun send(command: String, timeoutMs: Long = 2000): String {
        val out = output ?: throw IOException("No conectado")
        val inp = input ?: throw IOException("No conectado")

        // Descarta restos de respuestas anteriores
        while (inp.available() > 0) inp.read()

        out.write((command + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (inp.available() > 0) {
                val c = inp.read()
                if (c == -1) throw IOException("Conexión cerrada")
                if (c.toChar() == '>') return clean(sb.toString())
                sb.append(c.toChar())
            } else {
                Thread.sleep(5)
            }
        }
        throw ObdTimeoutException("Sin respuesta a $command")
    }

    // ---------------------------------------------------------------- GMLAN (módulos GM/Opel)
    // Peticiones a 0x24x, respuestas por 0x64x (ISO-TP) y 0x54x (tramas UUDT con los códigos).

    private fun sendQuiet(cmd: String) {
        try { send(cmd) } catch (ignored: ObdTimeoutException) { }
    }

    /**
     * Filtro de recepción con comodines X (ATCRA 6XX). Si el adaptador no entiende los comodines,
     * se hace lo mismo con filtro y máscara (ATCF/ATCM, de la v1.0).
     */
    @Synchronized
    private fun setRxFilter(pattern: String) {
        val r = try { send("ATCRA$pattern") } catch (e: ObdTimeoutException) { "?" }
        if (!r.contains("?") || 'X' !in pattern) return
        val filter = pattern.replace('X', '0')
        val mask = pattern.mapIndexed { i, c -> if (c == 'X') '0' else if (i == 0) '7' else 'F' }.joinToString("")
        sendQuiet("ATCF$filter")
        sendQuiet("ATCM$mask")
        clearFilterCmd = clearFilterCmd ?: listOf("ATCM000", "ATCF000")
    }

    /** Cómo quita este adaptador el filtro de recepción (se averigua la primera vez). */
    private var clearFilterCmd: List<String>? = null

    /**
     * Vuelve a escuchar todas las respuestas tras haber filtrado una dirección (ATCRA xxx).
     * Muchos ELM327 chinos («v1.5») no entienden «ATCRA» sin dirección y contestan «?»: el filtro
     * se quedaba puesto (p. ej. en el ABS) y a partir de ahí cualquier petición daba NO DATA. Se prueba ATCRA,
     * luego ATAR y, si no, máscara y filtro a cero (ATCM000 + ATCF000, que existen desde la v1.0).
     */
    @Synchronized
    private fun clearRxFilter() {
        clearFilterCmd?.let { cmds -> cmds.forEach { sendQuiet(it) }; return }
        for (option in listOf(listOf("ATCRA"), listOf("ATAR"), listOf("ATCM000", "ATCF000"))) {
            val ok = option.all { cmd ->
                try { !send(cmd).contains("?") } catch (e: ObdTimeoutException) { false }
            }
            if (ok) {
                clearFilterCmd = option
                return
            }
        }
    }

    /** Deja el adaptador como estaba para las lecturas normales. */
    @Synchronized
    fun restoreDefaults() {
        sendQuiet("ATCAF1")
        clearRxFilter()
        sendQuiet("ATH0")
        sendQuiet("ATST32")
        sendQuiet("ATAT1")
        currentHeader = null
    }

    /** ¿Responde un módulo en esta dirección? (TesterPresent $3E → $7E) */
    @Synchronized
    fun gmlanProbe(requestId: Int): Boolean {
        val rx = String.format("%03X", requestId + 0x400)
        sendQuiet("ATCAF1")
        send(String.format("ATSH%03X", requestId))
        send("ATCRA$rx")
        currentHeader = null
        val raw = try { send("3E", 800) } catch (e: ObdTimeoutException) { return false }
        return raw.replace(" ", "").contains("7E")
    }

    /**
     * Lee los códigos de un módulo con el servicio GMLAN $A9 81 (por máscara de estado).
     * Devuelve pares (código de 2 bytes, byte de tipo de fallo) o null si el módulo no lo admite.
     */
    @Synchronized
    fun gmlanReadDtcs(requestId: Int): List<Pair<Int, Int>>? {
        // Motor (7E0): responde por 7E8 y manda los códigos por 5E8. Resto (24x): por 64x y 54x.
        val low = String.format("%02X", (if (requestId >= 0x7E0) requestId + 8 else requestId) and 0xFF)
        try {
            send("ATCAF0")                                  // tramas en bruto: hay que poner el byte de longitud
            send(String.format("ATSH%03X", requestId))
            setRxFilter("X$low")                              // acepta 0x5xx (códigos) y 0x6xx/0x7xx (respuestas)
            // La centralita suele contestar «espera» (7F A9 78) y manda los códigos un rato después:
            // se amplía la espera del adaptador para no cortar antes de que lleguen
            sendQuiet("ATAT0")
            sendQuiet("ATSTFF")
            currentHeader = null
            val raw = send("03A98112", 6000)
            val result = mutableListOf<Pair<Int, Int>>()
            var negative = false
            for (line in raw.split('\n')) {
                val hex = line.replace(" ", "")
                if (hex.length < 4 || !hex.matches(Regex("[0-9A-Fa-f]+"))) continue
                val b = IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
                when {
                    b[0] == 0x81 && b.size >= 4 -> {
                        val dtc = (b[1] shl 8) or b[2]
                        if (dtc != 0) result.add(dtc to b[3])
                    }
                    // 7F A9 xx: rechazo, salvo 78 («espera, ahora te lo mando»)
                    b.size >= 3 && b[1] == 0x7F && b[2] == 0xA9 && b.getOrNull(3) != 0x78 -> negative = true
                }
            }
            return if (negative && result.isEmpty()) null else result
        } finally {
            restoreDefaults()
        }
    }

    /**
     * Pregunta a la vez a todos los módulos del bus (petición funcional $1A B0 a la dirección 0x101).
     * Devuelve pares (id de petición 0x24x, dirección de diagnóstico GM). Vacío si nadie contesta.
     */
    @Synchronized
    fun gmlanDiscover(): List<Pair<Int, Int>> {
        val found = linkedMapOf<Int, Int>()
        try {
            send("ATCAF0")
            send("ATH1")
            send("ATSH101")
            setRxFilter("6XX")
            sendQuiet("ATAT0")
            sendQuiet("ATSTFF")
            currentHeader = null
            val raw = try { send("FE021AB0", 4000) } catch (e: ObdTimeoutException) { "" }
            for (line in raw.split('\n')) {
                val hex = line.replace(" ", "").uppercase()
                if (hex.length < 11 || !hex.matches(Regex("[0-9A-F]+"))) continue
                val id = hex.substring(0, 3).toIntOrNull(16) ?: continue
                val data = hex.substring(3)
                // 03 5A B0 <dirección>
                if (id in 0x640..0x6FF && data.startsWith("035AB0")) {
                    found[id - 0x400] = data.substring(6, 8).toInt(16)
                }
            }
        } finally {
            restoreDefaults()
        }
        return found.toList()
    }

    /** ¿Es un adaptador con chip STN (vLinker MC/FS, OBDLink…)? Esos pueden cambiar al bus de confort. */
    @Synchronized
    fun isStn(): Boolean = try {
        send("STI", 1500).uppercase().contains("STN")
    } catch (e: Exception) {
        false
    }

    /**
     * Bus de confort GM (MS-CAN, 95 kbit/s): climatizador, cuadro, airbag, aparcamiento…
     * Solo con chip STN. Al terminar hay que volver con [useMsCan] (false).
     */
    @Synchronized
    fun useMsCan(on: Boolean): Boolean = try {
        // vLinker: OPL Monitor añade «VT SWGP GR1, BZF1» al leer los módulos del bus de confort
        // y «GR0» al volver (registro del 30/12/2026, cuadro, climatizador, airbag, aparcamiento)
        val vlinker = vtId.contains("vLinker", ignoreCase = true)
        if (!on && vlinker) sendQuiet("VT SWGP GR0, BZF1")
        val r = send(if (on) "STP63" else "ATSP6", 2000)
        if (on && vlinker) sendQuiet("VT SWGP GR1, BZF1")
        currentHeader = null
        r.contains("OK")
    } catch (e: Exception) {
        false
    }

    /** Borra los códigos de un módulo (GMLAN $04). true si el módulo lo confirma ($44). */
    @Synchronized
    fun gmlanClearDtcs(requestId: Int): Boolean {
        // Motor (7E0) responde por 7E8; el resto (24x) por 64x
        val rx = String.format("%03X", if (requestId >= 0x7E0) requestId + 8 else requestId + 0x400)
        try {
            send("ATCAF0")
            send(String.format("ATSH%03X", requestId))
            send("ATCRA$rx")
            sendQuiet("ATAT0")
            sendQuiet("ATSTFF")
            currentHeader = null
            val raw = send("0104", 5000).replace(" ", "").replace("\n", "")
            return raw.startsWith("0144") || raw.contains("0144")
        } finally {
            restoreDefaults()
        }
    }

    fun close() {
        try { socket?.close() } catch (ignored: IOException) { }
        socket = null
        input = null
        output = null
    }

    private fun clean(s: String): String =
        s.replace("\r", "\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SEARCHING") }
            .joinToString("\n")

    companion object {
        /** Longitud máxima del texto del cuadro (bytes) y de cada línea (caracteres). */
        const val DIC_MAX_BYTES = 59
        // El propio coche escribe «Control autom. d.» (17 caracteres) en una línea: con 16 hay margen
        const val DIC_MAX_LINE = 16
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
