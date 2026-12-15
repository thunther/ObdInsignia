package es.nando.obdinsignia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Indicador de RPM tipo reloj dibujado como un marco alrededor de la casilla:
 * empieza en la esquina inferior izquierda, sube, recorre la parte de arriba y baja hasta la inferior derecha.
 */
class RpmGaugeDrawable(private val density: Float) : Drawable() {

    /** 0..1 */
    var fraction = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidateSelf()
        }
    /** Color de la barra (verde, amarillo o rojo según las rpm y la temperatura del motor) */
    var barColor = 0xFF4CAF50.toInt()
        set(v) {
            field = v
            invalidateSelf()
        }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6 * density
        strokeCap = Paint.Cap.ROUND
        color = 0xFF3A3A3A.toInt()
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6 * density
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val part = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val inset = 5 * density
        val r = 14 * density
        val l = b.left + inset
        val t = b.top + inset
        val rt = b.right - inset
        val bt = b.bottom - inset
        path.reset()
        path.moveTo(l, bt)
        path.lineTo(l, t + r)
        path.arcTo(RectF(l, t, l + 2 * r, t + 2 * r), 180f, 90f)
        path.lineTo(rt - r, t)
        path.arcTo(RectF(rt - 2 * r, t, rt, t + 2 * r), 270f, 90f)
        path.lineTo(rt, bt)
        canvas.drawPath(path, track)

        if (fraction > 0f) {
            val pm = PathMeasure(path, false)
            part.reset()
            pm.getSegment(0f, pm.length * fraction, part, true)
            bar.color = barColor
            canvas.drawPath(part, bar)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * Escala del cuentarrevoluciones: empieza en 5000 (diésel). Si alguna vez se pasa de 5000 rpm
 * cambia a 7000 (gasolina) y la mantiene un mes desde la última vez que se superó.
 */
object RpmZones {
    const val GREEN = 0xFF4CAF50.toInt()
    const val YELLOW = 0xFFFFC107.toInt()
    const val RED = 0xFFFF3B30.toInt()

    /**
     * Límites (amarillo desde, rojo desde) según la temperatura del refrigerante, para la escala diésel (5000).
     * En la escala de gasolina (7000) se multiplican por 1,4.
     *  - Frío (< 50 °C): amarillo a partir de 2000, rojo a partir de 2500
     *  - Tibio (50–59 °C): amarillo a partir de 2125, rojo a partir de 2725
     *  - Templado (60–69 °C): amarillo a partir de 2250, rojo a partir de 2950
     *  - Caliente (≥ 70 °C o sin dato): amarillo a partir de 2500, rojo a partir de 3400
     */
    fun limits(coolant: Double?, scaleMax: Int): Pair<Double, Double> {
        val (y, r) = when {
            coolant == null -> 2500.0 to 3400.0
            coolant < 50 -> 2000.0 to 2500.0
            coolant < 60 -> 2125.0 to 2725.0
            coolant < 70 -> 2250.0 to 2950.0
            else -> 2500.0 to 3400.0
        }
        val k = scaleMax / 5000.0
        return y * k to r * k
    }

    fun color(rpm: Double, coolant: Double?, scaleMax: Int): Int {
        val (y, r) = limits(coolant, scaleMax)
        return when {
            rpm > r -> RED
            rpm > y -> YELLOW
            else -> GREEN
        }
    }
}

/** Reloj del refrigerante: escala de 40 a 120 °C. Azul hasta 75, verde de 76 a 98 y rojo por encima. */
object CoolantGauge {
    const val MIN = 40.0
    const val MAX = 120.0
    const val BLUE = 0xFF2196F3.toInt()

    fun fraction(t: Double) = ((t - MIN) / (MAX - MIN)).toFloat()

    fun color(t: Double): Int = when {
        t <= 75 -> BLUE
        t <= 98 -> RpmZones.GREEN
        else -> RpmZones.RED
    }
}

object RpmScale {
    private const val PREFS = "obd"
    private const val KEY_UNTIL = "rpm_scale_7k_until"
    private const val MONTH_MS = 30L * 24 * 60 * 60 * 1000

    fun max(ctx: Context, rpm: Double?): Int {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (rpm != null && rpm > 5000) {
            prefs.edit().putLong(KEY_UNTIL, now + MONTH_MS).apply()
            return 7000
        }
        return if (prefs.getLong(KEY_UNTIL, 0L) > now) 7000 else 5000
    }
}
