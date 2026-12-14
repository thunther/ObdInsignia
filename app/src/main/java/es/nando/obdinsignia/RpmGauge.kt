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
    var redZone = false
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
            bar.color = if (redZone) 0xFFFF3B30.toInt() else 0xFFFF9800.toInt()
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
