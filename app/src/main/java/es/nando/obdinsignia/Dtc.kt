package es.nando.obdinsignia

/** Resultado de leer los códigos de avería. null = la centralita no respondió a ese modo. */
data class DtcResult(
    val stored: List<String>?,
    val pending: List<String>?,
    val error: String?,
    val permanent: List<String>? = null,
    val readiness: Readiness? = null,
    val clearStats: ClearStats? = null,
    /** Códigos propios de GM (servicio $A9) que no salen por los modos 03/07 */
    val gm: List<String>? = null
)

object Dtc {

    /**
     * Convierte los bytes de una respuesta de modo 03 / 07 en códigos tipo "P0401".
     * En CAN el primer byte es el número de códigos; el resto van de 2 en 2 bytes.
     */
    fun parse(bytes: IntArray?): List<String>? {
        if (bytes == null) return null
        var data = bytes.toList()
        if (data.size % 2 == 1) {
            val count = data[0]
            data = data.drop(1).take(count * 2)
        }
        val codes = LinkedHashSet<String>()
        for (i in 0 until data.size / 2) {
            val a = data[i * 2]
            val b = data[i * 2 + 1]
            if (a == 0 && b == 0) continue
            codes.add(decode(a, b))
        }
        return codes.toList()
    }

    fun decode(a: Int, b: Int): String {
        val letter = "PCBU"[(a shr 6) and 3]
        val firstDigit = (a shr 4) and 3
        return String.format("%c%d%X%02X", letter, firstDigit, a and 0xF, b)
    }
}
