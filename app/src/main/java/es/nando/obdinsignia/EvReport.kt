package es.nando.obdinsignia

/**
 * Lectura de un coche eléctrico (o que no da RPM por OBD) para enviarla al desarrollador y añadir más
 * modelos a la pestaña «Batería EV». Se hace una vez por coche y solo con permiso del usuario.
 *
 * Nunca se lee el bastidor por los DID 22F190/0902 aquí: el informe lleva solo los 8 primeros caracteres,
 * que añade quien lo envía.
 */
object EvReport {

    /** Cabeceras donde suelen estar el motor, la batería y la electrónica de potencia de los eléctricos */
    private val PROBE_HEADERS = listOf("7E0", "7E1", "7E2", "7E3", "7E4", "7E5", "7E6", "7E7", "782", "783", "784", "785")

    /** Peticiones típicas de BMS de varias marcas (BYD 220005, Hyundai/Kia 2101 y 220101, MG/SAIC 22B046) */
    private val PROBE_COMMANDS = listOf("220005", "220101", "2101", "22B046")

    /** Rangos que se recorren cuando contesta el BMS de BYD (así salen datos de otros modelos) */
    private val BYD_RANGES = listOf(
        "7E7" to (0x0000..0x01FF),
        "7E7" to (0x1FF0..0x2010),
        "7E2" to (0x0000..0x003F),
        "7E2" to (0x0200..0x021F)
    )

    private fun hex(b: IntArray) = b.joinToString(" ") { String.format("%02X", it) }

    private fun q(conn: ObdConnection, header: String, cmd: String, timeoutMs: Long): IntArray? =
        try { conn.query(header, cmd, timeoutMs) } catch (e: Exception) { null }

    /** Hace la lectura (tarda de 30 s a 1 min). [onStep] recibe el avance para la barra de estado. */
    fun run(conn: ObdConnection, onStep: (String) -> Unit): String = buildString {
        onStep("Leyendo el coche eléctrico para el desarrollador…")
        append("-- Modo 01 (PID que dice tener) --\n")
        var base = 0
        while (base <= 0xA0) {
            val b = q(conn, "7DF", String.format("01%02X", base), 2000) ?: break
            append(String.format("01%02X", base)).append(" → ").append(hex(b)).append('\n')
            if (b.size < 4 || (b[3] and 1) == 0) break
            base += 0x20
        }

        append("\n-- Centralitas que contestan --\n")
        var byd = false
        for ((i, h) in PROBE_HEADERS.withIndex()) {
            onStep("Leyendo el coche eléctrico · centralita ${i + 1}/${PROBE_HEADERS.size}")
            for (cmd in PROBE_COMMANDS) {
                val b = q(conn, h, cmd, 800) ?: continue
                append("$h $cmd → ${hex(b)}\n")
                if (h == "7E7" && cmd == "220005") byd = true
            }
        }

        if (byd) {
            append("\n-- BYD: recorrido de datos (22 + DID) --\n")
            val total = BYD_RANGES.sumOf { it.second.count() }
            var done = 0
            for ((h, range) in BYD_RANGES) {
                for (did in range) {
                    done++
                    if (done % 20 == 0) onStep("Leyendo la batería del coche · ${done * 100 / total} %")
                    val cmd = String.format("22%04X", did)
                    val b = q(conn, h, cmd, 600) ?: continue
                    append("$h $cmd → ${hex(b)}\n")
                }
            }
        }
    }
}
