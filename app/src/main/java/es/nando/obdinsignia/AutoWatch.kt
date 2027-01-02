package es.nando.obdinsignia

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Vigilancia automática sin abrir la app (la arranca [MonitorService] al encender la pantalla del coche
 * o al conectarse el móvil al Bluetooth del coche). Es una versión ligera de lo que hace la pantalla
 * principal: se conecta al adaptador y vigila la regeneración del FAP, la temperatura del motor, el
 * termostato y el embrague, con ventanas flotantes, notificaciones y avisos en el cuadro (vLinker + Opel).
 * Al abrir la app, ella toma el relevo de la conexión ([stopAndWait]).
 */
object AutoWatch {

    const val KEY_ENABLED = "auto_watch"
    /** Dirección del Bluetooth del coche (manos libres) para arrancar en el móvil; vacío = solo al encender */
    const val KEY_CAR_BT = "auto_watch_car_bt"

    private const val CHANNEL = "auto_watch_alerts"
    private const val ALERT_ID = 4343
    private const val POLL_MS = 3000L
    private const val RETRY_MS = 10_000L
    /** Tras activarse el Bluetooth, espera antes del primer intento */
    private const val BT_SETTLE_MS = 6000L
    private const val DIC_REFRESH_MS = 2500L

    /** La app está abierta (ella lleva la conexión): la vigilancia automática no arranca */
    @Volatile var appOpen = false
    @Volatile private var job: Job? = null
    @Volatile private var conn: ObdConnection? = null
    @Volatile var status: String = ""
        private set

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(KEY_ENABLED, false)
    val isRunning get() = job?.isActive == true

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- Registro (para ver qué pasó)

    private const val KEY_LOG = "auto_watch_log"
    private const val LOG_LINES = 30

    /** Apunta un paso con la hora (se ve en «Vigilancia automática» → «Ver registro»). */
    fun log(ctx: Context, text: String) {
        try {
            val p = prefs(ctx)
            val line = java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()) + "  " + text
            val lines = (p.getString(KEY_LOG, "").orEmpty().split('\n').filter { it.isNotBlank() } + line).takeLast(LOG_LINES)
            p.edit().putString(KEY_LOG, lines.joinToString("\n")).apply()
        } catch (e: Exception) {
        }
    }

    fun logText(ctx: Context): String = prefs(ctx).getString(KEY_LOG, "").orEmpty()

    /** Arranca la vigilancia (si no está ya). [onStatus] actualiza la notificación fija del servicio. */
    @Synchronized
    fun start(ctx: Context, origin: String, onStatus: (String) -> Unit) {
        if (isRunning) return
        val app = ctx.applicationContext
        log(app, "Arranca la vigilancia ($origin)")
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            Stats.track("vigilancia_auto", mapOf("evento" to "arranca", "origen" to origin))
            var since = System.currentTimeMillis()
            var attempts = 0
            while (isActive) {
                try {
                    if (ObdPause.isPaused(app)) {
                        status = "OBD libre hasta las ${ObdPause.untilText(app)}"
                        onStatus(status)
                        delay(RETRY_MS)
                        continue
                    }
                    // Tras encender la pantalla el Bluetooth tarda en activarse: se espera a que esté listo
                    if (!waitBluetooth(app, onStatus)) continue
                    attempts++
                    runSession(app, onStatus) {
                        log(app, "Conectado al adaptador (intento $attempts, a los ${(System.currentTimeMillis() - since) / 1000} s)")
                        Stats.track("vigilancia_auto", mapOf("evento" to "conectada", "origen" to origin,
                            "intentos" to attempts, "segundos" to (System.currentTimeMillis() - since) / 1000))
                        attempts = 0
                    }
                    log(app, "Fin de la conexión con el adaptador")
                    since = System.currentTimeMillis()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status = "Esperando al coche…"
                    onStatus(status)
                    // Solo los primeros fallos, para no llenar el registro si el coche está apagado
                    if (attempts == 0) { log(app, "Conexión con el adaptador perdida"); since = System.currentTimeMillis() }
                    else if (attempts <= 3 || attempts % 30 == 0) log(app, "Intento $attempts sin conexión: ${e.message ?: e.javaClass.simpleName}")
                } finally {
                    conn?.close()
                    conn = null
                }
                // Espera al siguiente intento; al despertar la pantalla se adelanta ([wakeUp])
                withTimeoutOrNull(RETRY_MS) { wake.receive() }
            }
        }
    }

    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /**
     * Espera a que el Bluetooth esté encendido; cuando acaba de encenderse, deja unos segundos más
     * para que termine de arrancar (si se conecta enseguida, el primer intento suele fallar).
     */
    @Suppress("MissingPermission")
    private suspend fun waitBluetooth(ctx: Context, onStatus: (String) -> Unit): Boolean {
        val bt = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return false
        if (bt.isEnabled) return true
        status = "Esperando a que se active el Bluetooth…"
        onStatus(status)
        // Algunas pantallas de coche dejan el Bluetooth de Android apagado al arrancar (el manos libres va
        // en otro módulo): hasta Android 12 la app lo puede encender ella misma
        if (enableBluetooth(ctx, bt)) log(ctx, "Bluetooth apagado: la app lo enciende")
        else log(ctx, "Bluetooth aún apagado: esperando")
        val start = System.currentTimeMillis()
        while (!bt.isEnabled) {
            withTimeoutOrNull(2000) { wake.receive() }
            if (System.currentTimeMillis() - start > 5 * 60_000) return false   // se reintenta desde el bucle
        }
        log(ctx, "Bluetooth activado a los ${(System.currentTimeMillis() - start) / 1000} s")
        delay(BT_SETTLE_MS)
        return true
    }

    /** Enciende el Bluetooth sin preguntar (posible hasta Android 12). false si no se puede. */
    @Suppress("DEPRECATION", "MissingPermission")
    fun enableBluetooth(ctx: Context, bt: android.bluetooth.BluetoothAdapter): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= 33) return false
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return false
        return try { bt.enable() } catch (e: Exception) { false }
    }

    /** La pantalla ha despertado o ha vuelto el Bluetooth: reintenta la conexión sin esperar. */
    fun wakeUp() {
        if (isRunning && conn == null) wake.trySend(Unit)
    }

    /** Para la vigilancia y espera a que suelte el adaptador (Bluetooth solo admite una conexión). */
    suspend fun stopAndWait() {
        val j = job ?: return
        j.cancel()
        conn?.close()   // corta una lectura en curso
        withTimeoutOrNull(4000) { j.join() }
        job = null
    }

    fun stop() {
        job?.cancel()
        conn?.close()
        job = null
    }

    // ---------------------------------------------------------------- Una conexión

    @Suppress("MissingPermission")
    private suspend fun runSession(ctx: Context, onStatus: (String) -> Unit, onConnected: () -> Unit) {
        val p = prefs(ctx)
        val address = p.getString("last_device", null) ?: run {
            status = "Elige el adaptador en la app"
            onStatus(status)
            return
        }
        val bt = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
        val device = bt.getRemoteDevice(address)
        status = "Conectando con el adaptador…"
        onStatus(status)
        val c = ObdConnection(device)
        conn = c
        c.connect()
        c.initialize(p.getString("adapter_proto_$address", null))
        if (c.protocolNum.isNotEmpty()) p.edit().putString("adapter_proto_$address", c.protocolNum).apply()

        val gm = isGm(p, address)
        val manual = p.getString("gearbox_$address", null) == "manual"
        val dic = gm && c.canWriteDic && p.getBoolean("dic_messages", true) &&
            (c.dicMode != ObdConnection.DicMode.STN || p.getBoolean("adapter_dic_$address", false))
        val regen = RegenMonitor()
        val noData = HashSet<String>()

        var coolantAlerted = false
        var hotSeen = false
        var thermoBelowSince = 0L
        var thermoAlerted = false
        var clutchSince = 0L
        var clutchAlerted = false
        var dicText: String? = null
        var dicUntil = 0L
        var dicChime = false
        var dicLast = 0L
        var chimed25 = false

        fun alert(kind: String, icon: String, title: String, text: String, dicMsg: String?) {
            val shown = Popup.show(ctx, icon, title, text, 0xFFD32F2F.toInt())
            notify(ctx, title, text)
            if (dic && dicMsg != null) {
                dicText = dicMsg
                dicUntil = System.currentTimeMillis() + 15_000
                dicChime = true
                dicLast = 0L
            }
            trackAlert(kind, shown, dic && dicMsg != null)
        }

        fun q(header: String, cmd: String): IntArray? = try { c.query(header, cmd) } catch (e: ObdTimeoutException) { null }

        onConnected()
        status = "Vigilando"
        onStatus(status)
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            if (ObdPause.isPaused(ctx)) return   // el usuario ha liberado el OBD: se suelta el adaptador
            val now = System.currentTimeMillis()
            val coolant = q("7DF", "0105")?.getOrNull(0)?.let { it - 40.0 }
            val rpm = q("7DF", "010C")?.let { if (it.size >= 2) (it[0] * 256 + it[1]) / 4.0 else null }
            val running = rpm != null && rpm > 400

            // Datos de Opel para la regeneración y el embrague
            val readings = HashMap<String, Double>()
            if (gm) {
                for (cmd in RegenMonitor.WATCHED + if (manual) setOf("221125") else emptySet()) {
                    if (cmd in noData) continue
                    val def = CustomPidStore.known("7E0", cmd)
                    val bytes = q("7E0", cmd)
                    if (bytes == null) { noData += cmd; continue }
                    readings[cmd] = if (cmd == "221125") Formula("{A:2}").eval(bytes)
                        else Formula(def?.formula ?: "A").eval(bytes)
                }
            }

            // Temperatura del motor
            if (coolant != null) {
                if (coolant >= 110 && !coolantAlerted) {
                    coolantAlerted = true
                    alert("refrigerante", "🔥", "Motor muy caliente: ${coolant.roundToInt()} °C",
                        "Para en cuanto puedas y deja el motor al ralentí", "ATENCION\r\nRefrigerante\r\n${coolant.roundToInt()} C\r\nMuy caliente")
                } else if (coolant < 105) coolantAlerted = false
                // Termostato: pasó de 80 °C y se queda por debajo de 75 °C con el motor en marcha
                if (coolant > 80) hotSeen = true
                if (hotSeen && coolant < 75 && running && !thermoAlerted) {
                    if (thermoBelowSince == 0L) thermoBelowSince = now
                    if (now - thermoBelowSince >= 20_000) {
                        thermoAlerted = true
                        alert("termostato", "🌡️", "Posible avería del termostato",
                            "El motor estaba a más de 80 °C y ha bajado a ${coolant.roundToInt()} °C",
                            "Posible fallo\r\ndel termostato\r\nMotor a ${coolant.roundToInt()} C")
                    }
                } else thermoBelowSince = 0L
            }

            // Regeneración del FAP
            when (regen.update(readings)) {
                RegenMonitor.Event.STARTED -> {
                    chimed25 = false
                    val shown = Popup.show(ctx, "🔥", "Regeneración del FAP en marcha", "Mantén una marcha constante y no apagues el motor", 0xFFFF9800.toInt())
                    notify(ctx, "Regeneración del FAP en marcha", "Mantén una marcha constante y no apagues el motor")
                    trackAlert("regeneracion_inicio", shown, dic)
                    dicChime = true
                }
                RegenMonitor.Event.FINISHED -> {
                    val left = RegenMonitor.soot(readings)?.roundToInt()?.coerceIn(0, 100)
                    val msg = left?.let { "Filtro al $it %" } ?: "El filtro se ha limpiado"
                    val shown = Popup.show(ctx, "✅", "Regeneración del FAP terminada", msg, 0xFF43A047.toInt())
                    notify(ctx, "Regeneración del FAP terminada", msg)
                    trackAlert("regeneracion_fin", shown, dic, left)
                    if (dic) {
                        dicText = "FAP\r\nRegeneracion\r\ncompletada" + (left?.let { "\r\nFiltro al $it%" } ?: "")
                        dicUntil = now + 12_000; dicChime = true; dicLast = 0L
                    }
                }
                RegenMonitor.Event.INTERRUPTED -> {
                    val shown = Popup.show(ctx, "⚠️", "Regeneración del FAP interrumpida", "Se terminará en el próximo viaje largo", 0xFFFF9800.toInt())
                    trackAlert("regeneracion_interrumpida", shown, dic)
                    notify(ctx, "Regeneración del FAP interrumpida", "Se terminará en el próximo viaje largo")
                    if (dic) { dicText = "FAP\r\nRegeneracion\r\ninterrumpida"; dicUntil = now + 12_000; dicChime = true; dicLast = 0L }
                }
                null -> Unit
            }

            // Embrague pisado en una parada larga (cambio manual)
            val speed = q("7DF", "010D")?.getOrNull(0)
            if (manual && readings["221125"]?.let { it >= 1 } == true && speed == 0 && running) {
                if (clutchSince == 0L) clutchSince = now
                if (!clutchAlerted && now - clutchSince > 30_000) {
                    clutchAlerted = true
                    val shown = Popup.show(ctx, "🦶", "Parada larga con el embrague pisado", "Pon punto muerto y suelta el embrague", 0xFFFF9800.toInt(), seconds = 6)
                    trackAlert("embrague", shown, dic)
                    if (dic) { dicText = "Parada larga\r\nponga NEUTRAL y\r\nsuelte embrague"; dicUntil = now + 15_000; dicChime = true; dicLast = 0L }
                }
            } else { clutchSince = 0L; clutchAlerted = false }

            // Cuadro: aviso suelto o progreso de la regeneración
            if (dic) {
                val progress = readings[RegenMonitor.STATUS]?.roundToInt()?.coerceIn(0, 100)
                val text = when {
                    now < dicUntil -> dicText
                    regen.active -> "FAP\r\nRegenerando\r\n" + (progress?.let { "$it%" } ?: "en curso") + "\r\n\r\n(nando_OBD2)"
                    else -> null
                }
                if (regen.active && progress != null && progress >= 25 && !chimed25) { chimed25 = true; dicChime = true }
                if (text != null && now - dicLast >= DIC_REFRESH_MS) {
                    dicLast = now
                    c.dicText(text, chime = dicChime)
                    dicChime = false
                }
            }

            status = buildString {
                append("Vigilando")
                coolant?.let { append(" · ${it.roundToInt()} °C") }
                readings[RegenMonitor.SOOT_TABLE]?.let { append(" · FAP ${it.roundToInt()} %") }
                if (regen.active) append(" · regenerando")
            }
            onStatus(status)
            // Estadísticas guardadas sin conexión: se mandan en cuanto haya internet
            if (now - lastFlush > 60_000) { lastFlush = now; Stats.flushIfOnline() }
            delay(POLL_MS)
        }
    }

    private var lastFlush = 0L

    /**
     * Aviso dado en la vigilancia automática: para saber cuáles se usan. [popup]: si salió la ventana
     * flotante (false = sin permiso «encima de otras apps»), [cuadro]: si fue también al cuadro.
     */
    private fun trackAlert(tipo: String, popup: Boolean, cuadro: Boolean, filtro: Int? = null) {
        Stats.track("aviso_vigilancia", buildMap {
            put("tipo", tipo)
            put("modo", "automatica")
            put("ventana", if (popup) "si" else "no")
            put("cuadro", if (cuadro) "si" else "no")
            filtro?.let { put("filtro_final", it) }
        })
    }

    /** Opel / GM: ajuste manual, bastidor o la prueba de la primera conexión (igual que la app). */
    private fun isGm(p: android.content.SharedPreferences, address: String): Boolean {
        when (p.getString("brand_override", "auto")) {
            "gm" -> return true
            "otra" -> return false
        }
        val vin = p.getString("vin_$address", null)
        if (!vin.isNullOrEmpty()) return vin.take(3) in setOf("W0L", "W0V", "W0S", "VSX", "SED", "YS3", "KL1", "KL7", "KLA", "1G1", "1G6", "1GC", "2G1", "LSG")
        return p.getString("brand_probe_$address", "gm") == "gm"
    }

    private fun notify(ctx: Context, title: String, text: String) {
        try {
            val m = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                m.createNotificationChannel(NotificationChannel(CHANNEL, "Avisos de la vigilancia automática", NotificationManager.IMPORTANCE_HIGH))
            }
            val open = PendingIntent.getActivity(
                ctx, 5, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            m.notify(ALERT_ID, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())
        } catch (e: Exception) {
        }
    }
}
