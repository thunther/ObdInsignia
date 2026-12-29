package es.nando.obdinsignia

import android.content.Context
import kotlin.math.abs

/**
 * Control de pinchazos indirecto (como los coches sin sensores en las válvulas):
 * una rueda con poco aire tiene menos radio y gira más rápido que las otras.
 * Se compara cada rueda con la media de las otras tres, solo en recta, sin frenar y a velocidad estable,
 * y frente a una calibración hecha con las presiones correctas.
 */
class TireMonitor(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) {
            prefs.edit().putBoolean(KEY_ENABLED, v).apply()
        }

    /** Relación de cada rueda con la media de las otras tres, calibrada (null = sin calibrar) */
    var baseline: DoubleArray? = load()
        private set

    val lastCalibration: Long get() = prefs.getLong(KEY_CAL_TIME, 0L)

    // Calibración en curso: se guarda para continuar en los siguientes viajes (trayectos cortos o con curvas)
    var calibrating = prefs.getBoolean(KEY_CALIBRATING, false)
        private set
    private val calSum = prefs.getString(KEY_CAL_SUM, null)
        ?.split(",")?.mapNotNull { it.toDoubleOrNull() }
        ?.takeIf { it.size == 4 }?.toDoubleArray() ?: DoubleArray(4)
    private var calCount = prefs.getInt(KEY_CAL_COUNT, 0)

    /** Progreso de la calibración (0–100) */
    val calibrationPercent: Int get() = (calCount * 100 / CAL_SAMPLES).coerceAtMost(100)

    // Vigilancia del viaje
    private val tripSum = DoubleArray(4)
    private var tripCount = 0
    private var lastAvg: Double? = null
    private val warned = mutableSetOf<Int>()

    /** Último estado legible para la pantalla */
    var status: String = ""
        private set

    fun startCalibration() {
        calibrating = true
        calSum.fill(0.0)
        calCount = 0
        saveCalibrationProgress()
        resetTrip()
        status = "Calibrando… 0 %"
    }

    private fun saveCalibrationProgress() {
        prefs.edit()
            .putBoolean(KEY_CALIBRATING, calibrating)
            .putString(KEY_CAL_SUM, calSum.joinToString(","))
            .putInt(KEY_CAL_COUNT, calCount)
            .apply()
    }

    /** El adaptador se ha cambiado a otro coche: la calibración ya no vale (otras ruedas). */
    fun forget() {
        baseline = null
        calibrating = false
        calSum.fill(0.0)
        calCount = 0
        enabled = false
        prefs.edit().remove(KEY_BASELINE).remove(KEY_CAL_TIME).apply()
        saveCalibrationProgress()
        resetTrip()
        status = ""
    }

    fun resetTrip() {
        tripSum.fill(0.0)
        tripCount = 0
        lastAvg = null
        warned.clear()
    }

    /**
     * Nueva lectura. Devuelve el índice de la rueda sospechosa de pinchazo (0 del. izq., 1 del. der.,
     * 2 tras. izq., 3 tras. der.) la primera vez que se detecta en el viaje, o null.
     */
    fun addSample(w: List<Double>, steering: Double?, brake: Boolean?): Int? {
        if (!enabled && !calibrating) return null
        if (w.size != 4) return null
        val avg = w.average()
        val stable = lastAvg?.let { abs(avg - it) < 3.0 } ?: false
        lastAvg = avg
        // Calibración: hasta 140 km/h (autovía) para que termine antes; vigilancia: hasta 120
        val maxSpeed = if (calibrating) CAL_MAX_SPEED else 120.0
        val valid = w.all { it > 0 } && avg in 40.0..maxSpeed && stable &&
            steering != null && abs(steering) < 5.0 && brake != true
        if (!valid) return null

        val ratios = DoubleArray(4) { i ->
            val others = (0 until 4).filter { it != i }.map { w[it] }.average()
            w[i] / others
        }

        if (calibrating) {
            for (i in 0 until 4) calSum[i] += ratios[i]
            calCount++
            status = "Calibrando… $calibrationPercent % (se completa sola al circular en recta entre 40 y 140 km/h, aunque tarde varios viajes)"
            if (calCount >= CAL_SAMPLES) {
                val b = DoubleArray(4) { calSum[it] / calCount }
                save(b)
                baseline = b
                calibrating = false
                status = "Calibrado. Vigilando."
                saveCalibrationProgress()
            } else if (calCount % 10 == 0) {
                saveCalibrationProgress()   // no se pierde el avance si el viaje termina
            }
            return null
        }

        val b = baseline ?: run {
            status = "Sin calibrar: pulsa «Calibrar ruedas» después de revisar la presión"
            return null
        }
        for (i in 0 until 4) tripSum[i] += ratios[i]
        tripCount++
        // Desviación media de cada rueda frente a la calibración (positiva = gira más rápido)
        val dev = DoubleArray(4) { (tripSum[it] / tripCount / b[it] - 1.0) * 100.0 }
        status = "Vigilando (" + tripCount + " lecturas) · " +
            NAMES_SHORT.indices.joinToString("  ") { "${NAMES_SHORT[it]} ${"%+.1f".format(dev[it])}%" }
        if (tripCount >= MIN_SAMPLES) {
            for (i in 0 until 4) {
                if (dev[i] > ALERT_PERCENT && i !in warned) {
                    warned.add(i)
                    return i
                }
            }
        }
        // Ventana deslizante: los datos viejos van perdiendo peso para notar una pérdida reciente
        if (tripCount > MAX_SAMPLES) {
            for (i in 0 until 4) tripSum[i] = tripSum[i] / tripCount * MAX_SAMPLES * 0.9
            tripCount = (MAX_SAMPLES * 0.9).toInt()
        }
        return null
    }

    /** ¿Toca recordar que se revise la presión? (2 meses desde la última calibración, una vez al día) */
    fun reminderDue(): Boolean {
        if (!enabled) return false
        val now = System.currentTimeMillis()
        val cal = lastCalibration
        if (cal == 0L || now - cal < TWO_MONTHS_MS) return false
        val today = now / DAY_MS
        if (prefs.getLong(KEY_REMINDER_DAY, -1L) == today) return false
        prefs.edit().putLong(KEY_REMINDER_DAY, today).apply()
        return true
    }

    private fun save(b: DoubleArray) {
        prefs.edit()
            .putString(KEY_BASELINE, b.joinToString(","))
            .putLong(KEY_CAL_TIME, System.currentTimeMillis())
            .apply()
    }

    private fun load(): DoubleArray? = prefs.getString(KEY_BASELINE, null)
        ?.split(",")?.mapNotNull { it.toDoubleOrNull() }
        ?.takeIf { it.size == 4 }?.toDoubleArray()

    companion object {
        val NAMES = listOf("delantera izquierda", "delantera derecha", "trasera izquierda", "trasera derecha")
        private val NAMES_SHORT = listOf("DI", "DD", "TI", "TD")
        private const val CAL_SAMPLES = 200
        private const val CAL_MAX_SPEED = 140.0
        private const val MIN_SAMPLES = 90
        private const val MAX_SAMPLES = 600
        private const val ALERT_PERCENT = 1.5
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val TWO_MONTHS_MS = 61L * DAY_MS
        private const val KEY_ENABLED = "tire_enabled"
        private const val KEY_BASELINE = "tire_baseline"
        private const val KEY_CAL_TIME = "tire_cal_time"
        private const val KEY_REMINDER_DAY = "tire_reminder_day"
        private const val KEY_CALIBRATING = "tire_calibrating"
        private const val KEY_CAL_SUM = "tire_cal_sum"
        private const val KEY_CAL_COUNT = "tire_cal_count"

        const val EXPLANATION =
            "Cómo funciona\n" +
                "Una rueda con poco aire tiene menos diámetro y gira algo más rápido que las demás. " +
                "La app compara la velocidad de cada rueda (del módulo ABS) con las otras tres, solo en recta, " +
                "sin frenar y a velocidad estable entre 40 y 120 km/h (la calibración, hasta 140 km/h).\n\n" +
                "Limitaciones\n" +
                "• Detecta pinchazos y pérdidas claras de presión (aprox. 20–30 % o más), no una presión un poco baja.\n" +
                "• No detecta si pierden aire las cuatro ruedas a la vez (por ejemplo, con el paso del tiempo).\n" +
                "• El aviso no es instantáneo: necesita varios minutos de conducción en buenas condiciones.\n" +
                "• Hay que calibrar con las presiones correctas, y volver a calibrar al cambiar, rotar o inflar los neumáticos.\n" +
                "• Nieve, grava, ruedas de distinta medida o una rueda de repuesto pueden dar avisos falsos.\n" +
                "• Es una ayuda: no sustituye a revisar la presión con un manómetro. Cada 2 meses te recordará revisarla."
    }
}
