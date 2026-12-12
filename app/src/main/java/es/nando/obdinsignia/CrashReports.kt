package es.nando.obdinsignia

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Guarda en un archivo los cierres inesperados de la app (de cualquiera de sus procesos)
 * para enseñarlos la próxima vez que se abra.
 */
object CrashReports {

    private const val FILE = "last_crash.txt"

    fun install(ctx: Context, process: String) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Saver) return
        Thread.setDefaultUncaughtExceptionHandler(Saver(File(ctx.applicationContext.filesDir, FILE), process, previous))
    }

    fun read(ctx: Context): String? {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return null
        return try { f.readText() } catch (e: Exception) { null }
    }

    fun clear(ctx: Context) {
        File(ctx.filesDir, FILE).delete()
    }

    private class Saver(
        private val file: File,
        private val process: String,
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                file.writeText(
                    "nando_OBD2 v${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} · " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\nProceso: $process · Hilo: ${t.name}\n\n$sw"
                )
            } catch (ignored: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
    }
}
