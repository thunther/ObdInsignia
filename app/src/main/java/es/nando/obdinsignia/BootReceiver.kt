package es.nando.obdinsignia

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Al encender la pantalla del coche: si la vigilancia en segundo plano está activada, muestra una
 * notificación «Toca para empezar a vigilar». La app no se abre sola: la abre el usuario con un toque
 * (abrir apps en segundo plano sin que el usuario lo pida es lo que Google Play Protect considera dañino).
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action !in BOOT_ACTIONS) return
        val prefs = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE)
        // Vigilancia automática activada por el usuario: se arranca el servicio (sin abrir la app)
        if (AutoWatch.enabled(ctx) && prefs.getString(AutoWatch.KEY_CAR_BT, "").isNullOrEmpty()) {
            AutoWatch.log(ctx, "Pantalla encendida (${intent.action?.substringAfterLast('.')})")
            MonitorService.startAuto(ctx, "encendido")
            return
        }
        if (!prefs.getBoolean("background_watch", isHeadUnit(ctx))) return
        try {
            val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Inicio de la vigilancia", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val open = PendingIntent.getActivity(
                ctx, 2,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(MainActivity.EXTRA_BOOT, true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            manager.notify(
                ID,
                NotificationCompat.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("nando_OBD2")
                    .setContentText("Toca para empezar a vigilar el coche")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (e: Exception) {
        }
    }

    private fun isHeadUnit(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo("com.tw.carinfoservice", 0)
        true
    } catch (e: Exception) {
        try {
            Class.forName("android.tw.john.TWUtil", false, ctx.classLoader)
            true
        } catch (t: Throwable) {
            false
        }
    }

    companion object {
        private const val CHANNEL = "inicio"
        private const val ID = 4243
        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
