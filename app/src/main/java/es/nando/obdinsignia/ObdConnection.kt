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

    /** Configura el ELM327 y devuelve la descripción del protocolo detectado. */
    fun initialize(): String {
        send("ATZ", 4000)
        Thread.sleep(500)
        for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
            send(cmd)
        }
        val r = send("0100", 10000)
        if (ObdParser.dataBytes(r, "0100") == null) {
            throw IOException("La centralita no responde ($r). ¿Está el contacto puesto?")
        }
        currentHeader = null
        return send("ATDP")
    }

    /** Envía un comando OBD a la cabecera indicada y devuelve los bytes de datos (A, B, C…). */
    @Synchronized
    fun query(header: String, command: String, timeoutMs: Long = 2000): IntArray? {
        setHeader(header)
        val raw = send(command, timeoutMs)
        return ObdParser.dataBytes(raw, command)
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

    @Synchronized
    private fun setHeader(header: String) {
        if (header != currentHeader) {
            send("ATSH$header")
            // Módulos GMLAN (cabecera 24x): la respuesta llega por 64x, hay que decirle al adaptador que la escuche
            val gm = Regex("24[0-9A-F]").matches(header)
            val wasGm = currentHeader?.let { Regex("24[0-9A-F]").matches(it) } ?: true
            if (gm) send("ATCRA6" + header.substring(1)) else if (wasGm) send("ATCRA")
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

    /** Deja el adaptador como estaba para las lecturas normales. */
    @Synchronized
    fun restoreDefaults() {
        sendQuiet("ATCAF1")
        sendQuiet("ATCRA")
        sendQuiet("ATH0")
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
        val low = String.format("%02X", requestId and 0xFF)
        try {
            send("ATCAF0")                                  // tramas en bruto: hay que poner el byte de longitud
            send(String.format("ATSH%03X", requestId))
            send("ATCRAX$low")                              // acepta 0x54x (códigos) y 0x64x (respuestas)
            currentHeader = null
            val raw = send("03A98112", 3000)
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
                    b.size >= 3 && b[1] == 0x7F && b[2] == 0xA9 -> negative = true
                }
            }
            return if (negative && result.isEmpty()) null else result
        } finally {
            restoreDefaults()
        }
    }

    /** Borra los códigos de un módulo (GMLAN $04). true si el módulo lo confirma ($44). */
    @Synchronized
    fun gmlanClearDtcs(requestId: Int): Boolean {
        val rx = String.format("%03X", requestId + 0x400)
        try {
            send("ATCAF0")
            send(String.format("ATSH%03X", requestId))
            send("ATCRA$rx")
            currentHeader = null
            val raw = send("0104", 3000).replace(" ", "").replace("\n", "")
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
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
