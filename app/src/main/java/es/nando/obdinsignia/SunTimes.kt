package es.nando.obdinsignia

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Amanecer y atardecer a partir de la posición y la fecha (algoritmo del NOAA / almanaque náutico),
 * calculados en el propio dispositivo, sin Internet. Precisión de ±1-2 minutos.
 */
object SunTimes {

    /** Hora de amanecer y atardecer (milisegundos) del día de [day]; null si ese día no sale o no se pone el sol. */
    fun forDay(lat: Double, lon: Double, day: Calendar): Pair<Long, Long>? {
        val rise = compute(lat, lon, day, true) ?: return null
        val set = compute(lat, lon, day, false) ?: return null
        return rise to set
    }

    private fun compute(lat: Double, lon: Double, day: Calendar, sunrise: Boolean): Long? {
        val zenith = 90.833                       // con la refracción y el radio del sol
        val n = day.get(Calendar.DAY_OF_YEAR)
        val lngHour = lon / 15.0
        val t = n + ((if (sunrise) 6.0 else 18.0) - lngHour) / 24.0
        val m = 0.9856 * t - 3.289                // anomalía media
        var l = m + 1.916 * sin(rad(m)) + 0.020 * sin(rad(2 * m)) + 282.634
        l = norm(l, 360.0)                        // longitud verdadera
        var ra = deg(kotlin.math.atan(0.91764 * tan(rad(l))))
        ra = norm(ra, 360.0)
        ra += floor(l / 90.0) * 90.0 - floor(ra / 90.0) * 90.0
        ra /= 15.0
        val sinDec = 0.39782 * sin(rad(l))
        val cosDec = cos(asin(sinDec))
        val cosH = (cos(rad(zenith)) - sinDec * sin(rad(lat))) / (cosDec * cos(rad(lat)))
        if (cosH > 1 || cosH < -1) return null    // noche o día polar
        val h = (if (sunrise) 360.0 - deg(acos(cosH)) else deg(acos(cosH))) / 15.0
        val localT = h + ra - 0.06571 * t - 6.622
        val utHours = norm(localT - lngHour, 24.0)

        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH))
        }
        return utc.timeInMillis + (utHours * 3_600_000).toLong()
    }

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
    private fun norm(v: Double, max: Double) = ((v % max) + max) % max
}
