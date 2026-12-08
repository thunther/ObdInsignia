package es.nando.obdinsignia

import android.content.SharedPreferences

/**
 * Bit de una respuesta de modo 22 que se usa como testigo (por ejemplo, el manocontacto de aceite).
 * Hay alarma cuando (byte & mask) == alertValue, es decir, cuando está igual que con el motor parado.
 */
data class LampSource(
    val command: String,      // ej. 221234
    val byteIndex: Int,       // 0 = A, 1 = B…
    val mask: Int,            // bit que cambia
    val alertValue: Int       // valor del bit con el motor parado
) {
    fun isAlert(bytes: IntArray): Boolean? =
        bytes.getOrNull(byteIndex)?.let { (it and mask) == alertValue }

    fun describe(): String =
        "$command · byte ${'A' + byteIndex} · bit ${Integer.numberOfTrailingZeros(mask)}"

    fun save(prefs: SharedPreferences, prefix: String) {
        prefs.edit()
            .putString("${prefix}_cmd", command)
            .putInt("${prefix}_byte", byteIndex)
            .putInt("${prefix}_mask", mask)
            .putInt("${prefix}_alert", alertValue)
            .apply()
    }

    companion object {
        fun load(prefs: SharedPreferences, prefix: String): LampSource? {
            val cmd = prefs.getString("${prefix}_cmd", null) ?: return null
            return LampSource(
                cmd,
                prefs.getInt("${prefix}_byte", 0),
                prefs.getInt("${prefix}_mask", 1),
                prefs.getInt("${prefix}_alert", 0)
            )
        }

        fun clear(prefs: SharedPreferences, prefix: String) {
            prefs.edit()
                .remove("${prefix}_cmd").remove("${prefix}_byte")
                .remove("${prefix}_mask").remove("${prefix}_alert")
                .apply()
        }
    }
}

object PidScanner {

    const val DEFAULT_RANGES = "1000-14FF, 2000-20FF, 3000-33FF"

    /** "1000-14FF, 2000-20FF" → lista de rangos. null si el texto no es válido. */
    fun parseRanges(text: String): List<IntRange>? {
        val ranges = mutableListOf<IntRange>()
        for (part in text.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }) {
            val bounds = part.split('-')
            if (bounds.size != 2) return null
            val start = bounds[0].trim().toIntOrNull(16) ?: return null
            val end = bounds[1].trim().toIntOrNull(16) ?: return null
            if (start > end || end > 0xFFFF) return null
            ranges.add(start..end)
        }
        return ranges.ifEmpty { null }
    }

    fun command(did: Int) = String.format("22%04X", did)

    /** Bit que pasa de un valor a otro entre "motor parado" y "motor en marcha". */
    data class Candidate(
        val did: Int,
        val byteIndex: Int,
        val mask: Int,
        val offByte: Int,
        val onByte: Int
    ) {
        fun toLampSource() = LampSource(command(did), byteIndex, mask, offByte and mask)
    }

    /**
     * Busca bytes que cambian en un solo bit. Primero los más prometedores:
     * respuestas cortas y bytes que solo valen 0/1 o un único bit.
     */
    fun candidates(off: Map<Int, IntArray>, on: Map<Int, IntArray>): List<Candidate> {
        val result = mutableListOf<Candidate>()
        for ((did, a) in off) {
            val b = on[did] ?: continue
            for (i in 0 until minOf(a.size, b.size)) {
                val x = a[i] xor b[i]
                if (x != 0 && (x and (x - 1)) == 0) {
                    result.add(Candidate(did, i, x, a[i], b[i]))
                }
            }
        }
        return result.sortedWith(
            compareBy<Candidate>(
                { off[it.did]?.size ?: 99 },
                { if ((it.offByte or it.onByte) == it.mask) 0 else 1 }
            ).thenBy { it.did }
        )
    }

    /** Informe en texto para compartir. */
    fun report(off: Map<Int, IntArray>, on: Map<Int, IntArray>): String {
        fun hex(b: IntArray?) = b?.joinToString(" ") { String.format("%02X", it) } ?: "-"
        val sb = StringBuilder("nando_OBD2 · escaneo de PIDs (cabecera 7E0)\n")
        sb.append("DID\tmotor parado\tmotor en marcha\n")
        for ((did, a) in off) {
            val b = on[did]
            val mark = if (b != null && !a.contentEquals(b)) " *" else ""
            sb.append(String.format("%04X", did)).append('\t').append(hex(a)).append('\t').append(hex(b)).append(mark).append('\n')
        }
        return sb.toString()
    }
}
