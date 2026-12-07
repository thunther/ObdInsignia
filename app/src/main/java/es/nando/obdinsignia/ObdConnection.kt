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
