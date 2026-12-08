package es.nando.obdinsignia

/** Un monitor de emisiones del modo 01 PID 01. */
data class Monitor(val name: String, val supported: Boolean, val complete: Boolean)

/** Estado de los monitores de emisiones y del testigo de avería (MIL). */
data class Readiness(
    val milOn: Boolean,
    val storedCount: Int,
    val diesel: Boolean,
    val monitors: List<Monitor>
) {
    val supported get() = monitors.filter { it.supported }
    val incomplete get() = supported.filter { !it.complete }

    companion object {
        private val CONTINUOUS = listOf("Fallos de combustión", "Sistema de combustible", "Componentes")
        private val DIESEL = listOf(
            "Catalizador (NMHC)", "Sistema NOx / SCR", null, "Presión del turbo",
            null, "Sensor de gases de escape", "Filtro de partículas (FAP)", "EGR / distribución variable"
        )
        private val PETROL = listOf(
            "Catalizador", "Catalizador calefactado", "Sistema EVAP", "Aire secundario",
            null, "Sonda lambda", "Calentador de sonda lambda", "EGR / distribución variable"
        )

        /** [b] = bytes A, B, C, D de la respuesta a 0101. */
        fun parse(b: IntArray?): Readiness? {
            if (b == null || b.size < 4) return null
            val (a, bb, c, d) = b
            val diesel = (bb and 0x08) != 0
            val monitors = mutableListOf<Monitor>()
            for (i in 0..2) {
                monitors.add(Monitor(CONTINUOUS[i], (bb and (1 shl i)) != 0, (bb and (1 shl (i + 4))) == 0))
            }
            val names = if (diesel) DIESEL else PETROL
            for (i in 0..7) {
                val name = names[i] ?: continue
                monitors.add(Monitor(name, (c and (1 shl i)) != 0, (d and (1 shl i)) == 0))
            }
            return Readiness((a and 0x80) != 0, a and 0x7F, diesel, monitors)
        }
    }
}

/** Datos desde el último borrado de códigos (PIDs 0121, 0130, 0131, 014E). */
data class ClearStats(
    val kmWithMil: Int?,
    val warmUps: Int?,
    val kmSinceClear: Int?,
    val minutesSinceClear: Int?
)
