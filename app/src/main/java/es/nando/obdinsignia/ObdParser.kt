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

        val s = hex.toString()
        val idx = s.indexOf(prefix)
        if (idx < 0) return null
        val data = s.substring(idx + prefix.length)
        return IntArray(data.length / 2) { data.substring(it * 2, it * 2 + 2).toInt(16) }
    }
}
