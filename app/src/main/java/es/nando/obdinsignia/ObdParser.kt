package es.nando.obdinsignia

object ObdParser {

    private val multiFrameLine = Regex("^[0-9A-F]:.*")
    private val lengthLine = Regex("^[0-9A-F]{3}$")
    private val hexLine = Regex("^[0-9A-F]+$")

    /**
     * Extrae los bytes de datos de una respuesta.
     * Para "010C" busca "410C" y devuelve lo que viene detrás; para "22XXXX" busca "62XXXX".
     * Soporta respuestas de varias tramas (ISO-TP) con el formato "0:...", "1:...".
     */
    fun dataBytes(raw: String, request: String): IntArray? {
        val req = request.replace(" ", "").uppercase()
        if (req.length < 2) return null
        val mode = req.substring(0, 2).toIntOrNull(16) ?: return null
        val prefix = String.format("%02X", mode + 0x40) + req.substring(2)

        // K-line / J1850 (sin tramas «0:»): cada línea repite la cabecera, p. ej. averías
        // «43 01 36 04 20 04 30» + «43 …» o el VIN «49 02 01 …» «49 02 02 …». Se quita en cada línea.
        val lines = raw.uppercase().split('\n', '\r').map { it.trim().replace(" ", "") }.filter { it.isNotEmpty() }
        if (lines.none { multiFrameLine.matches(it) }) {
            val parts = lines.filter { hexLine.matches(it) && it.startsWith(prefix) && !lengthLine.matches(it) }
            if (parts.size > 1) {
                val data = parts.joinToString("") { it.substring(prefix.length) }
                return IntArray(data.length / 2) { data.substring(it * 2, it * 2 + 2).toInt(16) }
            }
        }

        val s = hexOf(raw)
        val idx = s.indexOf(prefix)
        if (idx < 0) return null
        val data = s.substring(idx + prefix.length)
        return IntArray(data.length / 2) { data.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    private fun hexOf(raw: String): String {
        val hex = StringBuilder()
        for (line in raw.uppercase().split('\n')) {
            val l = line.trim().replace(" ", "")
            when {
                l.isEmpty() -> Unit
                multiFrameLine.matches(l) -> hex.append(l.substring(2))
                lengthLine.matches(l) -> Unit          // longitud total de la trama ISO-TP
                hexLine.matches(l) -> hex.append(l)
                else -> Unit                           // NO DATA, ?, STOPPED, etc.
            }
        }
        return hex.toString()
    }

    /** Bytes de datos de los PID del modo 01 que se pueden pedir juntos (longitud fija). */
    val MULTI_PID_LEN = mapOf(
        0x04 to 1, 0x05 to 1, 0x0B to 1, 0x0C to 2, 0x0D to 1, 0x0F to 1, 0x10 to 2, 0x11 to 1,
        0x1F to 2, 0x23 to 2, 0x2C to 1, 0x2D to 1, 0x2F to 1, 0x31 to 2, 0x33 to 1, 0x42 to 2,
        0x45 to 1, 0x46 to 1, 0x49 to 1, 0x4A to 1, 0x5C to 1, 0x61 to 1, 0x62 to 1, 0x63 to 2
    )

    /**
     * Respuesta a una petición de varios PID («01 0C 0D 0B…»): «41 0C AA BB 0D CC 0B DD…».
     * Devuelve los PID que han llegado (los no admitidos simplemente faltan),
     * un mapa vacío si la centralita dice NO DATA y null si la respuesta no se entiende.
     */
    fun multiPid(raw: String, pids: List<Int>): Map<Int, IntArray>? {
        if (raw.uppercase().contains("NO DATA")) return emptyMap()
        val s = hexOf(raw)
        var start = -1
        var i = 0
        while (i + 2 <= s.length) {
            if (s.startsWith("41", i)) { start = i + 2; break }
            i += 2
        }
        if (start < 0) return null
        val bytes = IntArray((s.length - start) / 2) { s.substring(start + it * 2, start + it * 2 + 2).toInt(16) }
        val out = HashMap<Int, IntArray>()
        var p = 0
        while (p < bytes.size) {
            val pid = bytes[p]
            // Algunas centralitas contestan cada PID en su propia trama: «41 05 5F» «41 0D 00»
            if (pid == 0x41 && 0x41 !in pids && out.isNotEmpty()) { p++; continue }
            if (pid !in pids || pid in out) return if (out.isEmpty()) null else if (bytes.drop(p).all { it == 0 || it == 0xAA || it == 0x55 }) out else null
            val len = MULTI_PID_LEN[pid] ?: return null
            if (p + 1 + len > bytes.size) return null
            out[pid] = bytes.copyOfRange(p + 1, p + 1 + len)
            p += 1 + len
        }
        return out
    }
}
