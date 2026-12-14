package es.nando.obdinsignia

/**
 * Detecta las regeneraciones del FAP a partir de los PIDs que respondan en el coche.
 *
 * Señales que usa, por orden de fiabilidad:
 *  - Estado de regeneración (223274) > 0. Si el coche lo da, MANDA: no se mira la temperatura.
 *  - Si no hay estado: temperatura de escape (2218DE / 22303A) por encima de [REGEN_TEMP_C]
 *    durante varias lecturas seguidas y con un valor creíble.
 *  - Contador de regeneraciones (2218E7) que sube
 * Para saber si terminó bien mira si se ha puesto a cero la distancia desde la última
 * regeneración (223807 / 223277) o si ha bajado mucho el hollín (2218E4 / 223275).
 */
class RegenMonitor {

    enum class Event { STARTED, FINISHED, INTERRUPTED }

    var active = false
        private set

    private var lastCounter: Double? = null
    private var kmAtStart: Double? = null
    private var sootAtStart: Double? = null
    private var quietLoops = 0
    private var engineOffLoops = 0
    private var hotLoops = 0

    /** [v]: valores leídos en esta vuelta, por comando (ej. "2218DE" → 610.0). */
    fun update(v: Map<String, Double>): Event? {
        val status = v[STATUS]
        val temp = v[TEMP_GM] ?: v[TEMP_TABLE]
        val counter = v[COUNTER_GM]
        val km = km(v)
        val soot = soot(v)

        val counterUp = counter != null && lastCounter.let { it != null && counter > it }
        if (counter != null) lastCounter = counter

        val hasLiveSignal = status != null || temp != null
        val tempHot = temp != null && temp >= REGEN_TEMP_C && temp <= MAX_CREDIBLE_TEMP_C
        hotLoops = if (tempHot) hotLoops + 1 else 0
        val signal = if (status != null) {
            status > 0                                   // el estado del coche manda
        } else {
            hotLoops >= HOT_LOOPS_TO_START || (active && tempHot)
        }

        // Sin estado ni temperatura solo podemos avisar del inicio, por el contador
        if (!hasLiveSignal) return if (counterUp) Event.STARTED else null

        if (!active) {
            if (signal || counterUp) {
                active = true
                kmAtStart = km
                sootAtStart = soot
                quietLoops = 0
                engineOffLoops = 0
                return Event.STARTED
            }
            return null
        }

        // Regeneración en marcha: esperamos unas vueltas sin señal antes de darla por acabada
        if (signal) {
            quietLoops = 0
            return null
        }
        quietLoops++
        if (quietLoops < QUIET_LOOPS_TO_END) return null

        active = false
        return if (finishedWell(km, soot)) Event.FINISHED else Event.INTERRUPTED
    }

    /** RPM leídas mientras hay una regeneración: si el motor se para, queda interrumpida. */
    fun onRpm(rpm: Double?): Event? {
        if (!active || rpm == null) return null
        engineOffLoops = if (rpm < 200) engineOffLoops + 1 else 0
        if (engineOffLoops >= 2) {
            active = false
            return Event.INTERRUPTED
        }
        return null
    }

    /** Se ha perdido la conexión (contacto quitado) en plena regeneración. */
    fun onDisconnect(): Event? {
        if (!active) return null
        active = false
        return Event.INTERRUPTED
    }

    private fun finishedWell(km: Double?, soot: Double?): Boolean {
        val k0 = kmAtStart
        val s0 = sootAtStart
        if (km != null && k0 != null) return km < k0 - 0.5           // el contador de km se reinició
        if (soot != null && s0 != null) return soot < s0 * 0.5       // el hollín bajó a menos de la mitad
        return true                                                  // sin datos para saber más
    }

    companion object {
        const val STATUS = "223274"
        const val TEMP_GM = "2218DE"
        const val TEMP_TABLE = "22303A"   // temperatura de escape en directo (EGT1)
        const val COUNTER_GM = "2218E7"
        const val KM_GM = "223807"
        const val KM_TABLE = "223277"
        const val SOOT_GM = "2218E4"
        const val SOOT_TABLE = "223275"

        /** Comandos que se leen siempre, aunque su casilla esté en otra pantalla. */
        val WATCHED = setOf(STATUS, TEMP_GM, TEMP_TABLE, COUNTER_GM, KM_GM, KM_TABLE, SOOT_GM, SOOT_TABLE)

        const val REGEN_TEMP_C = 520.0
        const val QUIET_LOOPS_TO_END = 4
        /** Lecturas seguidas por encima de [REGEN_TEMP_C] para dar por empezada una regeneración */
        const val HOT_LOOPS_TO_START = 3
        /** Por encima de esto la lectura no es creíble (fórmula equivocada) */
        const val MAX_CREDIBLE_TEMP_C = 900.0

        fun soot(v: Map<String, Double>): Double? = v[SOOT_GM] ?: v[SOOT_TABLE]
        fun km(v: Map<String, Double>): Double? = v[KM_GM] ?: v[KM_TABLE]
    }
}
