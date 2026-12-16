package es.nando.obdinsignia

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Liberar OBD 30 min»: el vLinker solo admite una app a la vez. Mientras dura la pausa,
 * nando_OBD2 se desconecta y no intenta reconectar, para que otra app de OBD pueda usarlo.
 * La caja CANbus de la pantalla sigue funcionando.
 */
object ObdPause {
    const val MINUTES = 30
    const val ACTION_PAUSE = "es.nando.obdinsignia.OBD_PAUSE"
    const val ACTION_RESUME = "es.nando.obdinsignia.OBD_RESUME"
    /** Aviso interno para la pantalla principal: la pausa ha cambiado */
    const val ACTION_CHANGED = "es.nando.obdinsignia.OBD_PAUSE_CHANGED"
    private const val KEY_UNTIL = "obd_pause_until"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE)

    fun until(ctx: Context): Long = prefs(ctx).getLong(KEY_UNTIL, 0L)

    fun isPaused(ctx: Context): Boolean = System.currentTimeMillis() < until(ctx)

    fun untilText(ctx: Context): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(until(ctx)))

    fun pause(ctx: Context) {
        prefs(ctx).edit().putLong(KEY_UNTIL, System.currentTimeMillis() + MINUTES * 60_000L).apply()
        changed(ctx)
    }

    fun resume(ctx: Context) {
        prefs(ctx).edit().putLong(KEY_UNTIL, 0L).apply()
        changed(ctx)
    }

    private fun changed(ctx: Context) {
        ctx.sendBroadcast(Intent(ACTION_CHANGED).setPackage(ctx.packageName))
        MonitorService.refresh(ctx)
    }
}

/** Botones de la notificación de vigilancia: «Liberar OBD 30 min» y «Reanudar ya». */
class ObdPauseReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ObdPause.ACTION_PAUSE -> {
                ObdPause.pause(ctx)
                Stats.track("obd_liberado")
            }
            ObdPause.ACTION_RESUME -> ObdPause.resume(ctx)
        }
    }
}
