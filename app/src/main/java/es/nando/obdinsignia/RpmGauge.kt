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
        strokeWidth = 9 * density   // 50 % más gruesa que al principio (6)
        strokeCap = Paint.Cap.ROUND
        color = 0xFF3A3A3A.toInt()
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 9 * density   // 50 % más gruesa que al principio (6)
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val part = Path()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 13 * density
        strokeCap = Paint.Cap.ROUND
        color = 0xFFFFFFFF.toInt()
    }

    /** Secuencia de luces ascendente hasta este momento (ms) */
    private var chaseUntil = 0L
    /** Secuencia de luces descendente continua (p. ej. durante la regeneración del FAP) */
    var reverseChase = false
        set(v) {
            if (field != v) {
                field = v
                invalidateSelf()
            }
        }

    /**
     * Modo volante: la barra sale del centro de la franja superior y crece hacia el lado del giro.
     * Los primeros [STEER_TOP] grados llenan la franja de arriba; el resto (hasta [STEER_MAX]) baja por el lateral.
     */
    var steeringMode = false
        set(v) {
            field = v
            invalidateSelf()
        }
    /** Ángulo del volante en grados (positivo = izquierda, negativo = derecha) */
    var steer = 0f
        set(v) {
            field = v
            invalidateSelf()
        }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

    /** Motor muy frío: el marco entero parpadea. */
    var blink = false
        set(v) {
            if (field != v) { field = v; invalidateSelf() }
        }

    /** Motor calentándose: un punto rojo recorre el marco cada [ballPeriodMs] ms (0 = sin punto). */
    var ballPeriodMs = 0L
        set(v) {
            if (field != v) { field = v; invalidateSelf() }
        }
    private val ball = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF3B30.toInt() }

    /** Lanza la secuencia de luces ascendente durante [ms] milisegundos. */
    fun chase(ms: Long = 5000) {
        chaseUntil = System.currentTimeMillis() + ms
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val inset = 7 * density   // margen para el trazo más grueso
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
        val now = System.currentTimeMillis()
        // Parpadeo: medio segundo visible, medio segundo apagado
        val hidden = blink && (now / 500) % 2 == 1L
        if (!hidden) canvas.drawPath(path, track)

        if (steeringMode) {
            drawSteering(canvas, l, t, rt, bt, r)
            return
        }

        if (fraction > 0f && !hidden) {
            val pm = PathMeasure(path, false)
            part.reset()
            pm.getSegment(0f, pm.length * fraction, part, true)
            bar.color = barColor
            canvas.drawPath(part, bar)
        }
        if (blink) invalidateSelf()

        // «Lanzamiento de pelota»: sale rápido desde abajo a la izquierda y frena al llegar al otro lado
        if (ballPeriodMs > 0) {
            val pm = PathMeasure(path, false)
            val p = (now % ballPeriodMs) / ballPeriodMs.toFloat()
            val eased = 1f - (1f - p) * (1f - p)
            val pos = FloatArray(2)
            pm.getPosTan(pm.length * eased, pos, null)
            canvas.drawCircle(pos[0], pos[1], 6.5f * density, ball)
            invalidateSelf()
        }

        // Secuencia de luces: 4 destellos que recorren el marco (hacia arriba o, al regenerar, hacia abajo)
        val ascending = now < chaseUntil
        if (ascending || reverseChase) {
            val pm = PathMeasure(path, false)
            val len = pm.length
            val seg = len * 0.06f
            val phase = (now % 1200L) / 1200f
            for (k in 0 until 4) {
                var p = (phase + k * 0.25f) % 1f
                if (!ascending) p = 1f - p
                val start = len * p
                part.reset()
                pm.getSegment(start, (start + seg).coerceAtMost(len), part, true)
                glow.color = if (ascending) 0xFFFFFFFF.toInt() else 0xFFFF9800.toInt()
                glow.alpha = (255 * (0.35f + 0.65f * (k + 1) / 4f)).toInt()
                canvas.drawPath(part, glow)
            }
            invalidateSelf()   // siguiente fotograma
        }
    }

    private fun drawSteering(canvas: Canvas, l: Float, t: Float, rt: Float, bt: Float, r: Float) {
        val cx = (l + rt) / 2f
        val a = steer.coerceIn(-STEER_MAX, STEER_MAX)
        val mag = kotlin.math.abs(a)
        if (mag >= 0.5f) {
            val left = (a > 0f) == STEER_POSITIVE_LEFT
            // Medio marco desde el centro de arriba hasta la esquina inferior del lado del giro
            part.reset()
            part.moveTo(cx, t)
            if (left) {
                part.lineTo(l + r, t)
                part.arcTo(RectF(l, t, l + 2 * r, t + 2 * r), 270f, -90f)
                part.lineTo(l, bt)
            } else {
                part.lineTo(rt - r, t)
                part.arcTo(RectF(rt - 2 * r, t, rt, t + 2 * r), 270f, 90f)
                part.lineTo(rt, bt)
            }
            val topLen = (cx - (l + r)) + (Math.PI * r / 2).toFloat()   // franja superior + curva
            val sideLen = bt - (t + r)
            val len = if (mag <= STEER_TOP) topLen * mag / STEER_TOP
                      else topLen + sideLen * (mag - STEER_TOP) / (STEER_MAX - STEER_TOP)
            val pm = PathMeasure(part, false)
            val seg = Path()
            pm.getSegment(0f, len.coerceAtMost(pm.length), seg, true)
            bar.color = barColor
            canvas.drawPath(seg, bar)
        }
        // Marca del centro (volante recto)
        canvas.drawCircle(cx, t, 3.5f * density, dot)
    }

    companion object {
        const val STEER_TOP = 90f
        const val STEER_MAX = 500f
        /** Signo del dato del módulo ABS: true si los grados positivos son giro a la izquierda */
        const val STEER_POSITIVE_LEFT = true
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

/** Reloj del refrigerante: escala de 40 a 120 °C. Azul hasta 75, verde hasta 95, naranja de 96 a 100 y rojo por encima. */
object CoolantGauge {
    const val MIN = 40.0
    const val MAX = 120.0
    const val BLUE = 0xFF2196F3.toInt()
    const val ORANGE = 0xFFFF9800.toInt()

    fun fraction(t: Double) = ((t - MIN) / (MAX - MIN)).toFloat()

    fun color(t: Double): Int = when {
        t <= 75 -> BLUE
        t < 96 -> RpmZones.GREEN
        t <= 100 -> ORANGE        // 96-100 °C: caliente, vigilar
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
