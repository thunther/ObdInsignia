package es.nando.obdinsignia

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * ¿La app la está usando un robot de pruebas de Google y no una persona?
 * Google prueba cada versión nueva (informe previo al lanzamiento / Firebase Test Lab) en emuladores
 * y móviles reales con robots que tocan todos los botones. No deben enviar registros ni estadísticas.
 */
object TestDevice {

    @Volatile private var cached: Boolean? = null

    fun isRobot(ctx: Context): Boolean {
        cached?.let { return it }
        val testLab = try {
            Settings.System.getString(ctx.contentResolver, "firebase.test.lab") == "true"
        } catch (e: Exception) {
            false
        }
        val emulator = Build.MODEL.startsWith("sdk_gphone") ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.FINGERPRINT.startsWith("generic") ||
            Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")
        // Los emuladores solo se excluyen en la versión de Play: en la de GitHub se usan para probar a mano
        // Pruebas automáticas que tocan la pantalla al azar (monkey)
        val monkey = try { ActivityManager.isUserAMonkey() } catch (e: Exception) { false }
        val result = testLab || monkey || (emulator && BuildConfig.FLAVOR == "play")
        cached = result
        return result
    }
}
