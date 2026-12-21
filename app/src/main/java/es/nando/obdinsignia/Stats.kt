package es.nando.obdinsignia

import android.app.Application
import android.content.Context
import com.aptabase.Aptabase
import java.util.UUID

/** Arranque de la app: prepara las estadísticas anónimas (Aptabase). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Stats.init(this)
    }
}

/**
 * Estadísticas de uso anónimas con Aptabase (https://aptabase.com).
 * Solo se envían si el usuario lo acepta. Se manda un identificador aleatorio de instalación
 * (no está ligado a la persona ni al dispositivo), la versión de la app y la de Android.
 */
object Stats {
    private const val PREFS = "obd"
    private const val KEY_CONSENT = "stats_consent"   // no existe = no ha contestado todavía
    private const val KEY_INSTALL = "stats_install_id"

    private var ready = false

    /** Estado del módulo CANbus de la pantalla: "desactivado", "activado" o "con datos" (se envía en cada evento) */
    @Volatile var canbus: String = "desactivado"
    private lateinit var appCtx: Context

    val available: Boolean get() = BuildConfig.APTABASE_KEY.isNotBlank()

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        if (!available) return
        try {
            Aptabase.instance.initialize(appCtx, BuildConfig.APTABASE_KEY)
            ready = true
        } catch (t: Throwable) {
            ready = false
        }
    }

    private fun prefs() = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** null = todavía no se le ha preguntado */
    fun consent(): Boolean? = if (prefs().contains(KEY_CONSENT)) prefs().getBoolean(KEY_CONSENT, false) else null

    fun setConsent(on: Boolean) {
        prefs().edit().putBoolean(KEY_CONSENT, on).apply()
    }

    fun installId(): String {
        prefs().getString(KEY_INSTALL, null)?.let { return it }
        val id = UUID.randomUUID().toString().substring(0, 8)
        prefs().edit().putString(KEY_INSTALL, id).apply()
        return id
    }

    /** Envía un evento si está permitido; nunca rompe la app si falla. */
    fun track(event: String, extra: Map<String, Any> = emptyMap()) {
        if (!ready || consent() != true) return
        if (TestDevice.isRobot(appCtx)) return   // robots de pruebas de Google: no cuentan
        try {
            val props = mutableMapOf<String, Any>(
                "instalacion" to installId(),
                "tienda" to BuildConfig.FLAVOR,
                "canbus" to canbus
            )
            props.putAll(extra)
            Aptabase.instance.trackEvent(event, props)
        } catch (t: Throwable) {
        }
    }
}
