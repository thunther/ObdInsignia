package es.nando.obdinsignia

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * Al encender la pantalla del coche: si la vigilancia en segundo plano está activada, abre la app
 * minimizada para que se conecte sola y empiece a vigilar sin tener que tocarla.
 *
 * Android solo deja abrir la app desde aquí si tiene el permiso «Mostrar sobre otras apps»
 * (el mismo de los avisos flotantes).
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action !in BOOT_ACTIONS) return
        val prefs = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("background_watch", isHeadUnit(ctx))) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(ctx)) return
        try {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(MainActivity.EXTRA_BOOT, true)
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
        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
