package es.nando.obdinsignia

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.aptabase.Aptabase
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
        flushIfOnline()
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

    /**
     * Envía un evento si está permitido; nunca rompe la app si falla.
     * Sin internet (pantallas de coche que no siempre tienen conexión) se guarda en una cola en el
     * teléfono y se manda al volver la conexión, marcado como «diferido» con la hora real del evento.
     */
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
            if (online()) {
                flushIfOnline()
                Aptabase.instance.trackEvent(event, props)
            } else {
                enqueue(event, props)
            }
        } catch (t: Throwable) {
        }
    }

    // ---------------------------------------------------------------- Cola sin conexión

    private const val KEY_QUEUE = "stats_queue"
    private const val MAX_QUEUE = 300

    private fun online(): Boolean = try {
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (t: Throwable) {
        true   // si no se puede saber, se intenta enviar como siempre
    }

    @Synchronized
    private fun enqueue(event: String, props: Map<String, Any>) {
        val queue = try { JSONArray(prefs().getString(KEY_QUEUE, "[]")) } catch (e: Exception) { JSONArray() }
        queue.put(JSONObject().put("e", event).put("t", System.currentTimeMillis()).put("p", JSONObject(props)))
        // Si se llena, se pierden los más antiguos
        val trimmed = if (queue.length() > MAX_QUEUE) JSONArray().apply {
            for (i in queue.length() - MAX_QUEUE until queue.length()) put(queue.get(i))
        } else queue
        prefs().edit().putString(KEY_QUEUE, trimmed.toString()).apply()
    }

    /** Manda los eventos guardados sin conexión (con «diferido», su hora y el retraso). */
    @Synchronized
    fun flushIfOnline() {
        if (!ready || consent() != true) return
        val raw = prefs().getString(KEY_QUEUE, null) ?: return
        if (!online()) return
        prefs().edit().remove(KEY_QUEUE).apply()
        try {
            val queue = JSONArray(raw)
            val now = System.currentTimeMillis()
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
            for (i in 0 until queue.length()) {
                val o = queue.getJSONObject(i)
                val t = o.getLong("t")
                val p = o.getJSONObject("p")
                val props = mutableMapOf<String, Any>()
                for (k in p.keys()) props[k] = p.get(k)
                props["diferido"] = "si"
                props["hora_evento"] = fmt.format(Date(t))
                props["retraso_min"] = ((now - t) / 60_000).toInt()
                Aptabase.instance.trackEvent(o.getString("e"), props)
            }
        } catch (t: Throwable) {
        }
    }
}
