package es.nando.obdinsignia

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Conexión con la caja CANbus de la pantalla (TopWay), en un PROCESO APARTE (":canbus",
 * ver AndroidManifest). Si algo falla aquí, solo se cae este proceso: la app principal
 * sigue funcionando. Se comunica con la app mediante broadcasts internos.
 */
class CanBusService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var car: TopWayCar? = null
    private var can: TwCanBus? = null
    private var logRequested = false
    private var startError: String? = null

    private val canLast = LinkedHashMap<Int, IntArray>()
    private val canCounts = HashMap<Int, Int>()
    private val canChanges = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val commands = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_START_LOG) startLog()
        }
    }

    override fun onCreate() {
        super.onCreate()
        CrashReports.install(this, "canbus")
        ContextCompat.registerReceiver(this, commands, IntentFilter(ACTION_START_LOG), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val c = TopWayCar(this) { d ->
                sendBroadcast(Intent(ACTION_CAR_DATA).setPackage(packageName).putExtras(d.toBundle()))
            }
            car = c
            c.start()
        } catch (t: Throwable) {
            startError = "${t.javaClass.simpleName}: ${t.message}"
        }
    }

    override fun onBind(intent: Intent?): IBinder = Binder()

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(commands) } catch (e: Exception) { }
        try { car?.stop() } catch (t: Throwable) { }
        try { can?.stop() } catch (t: Throwable) { }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Registro de mensajes

    private fun startLog() {
        if (can == null) {
            val c = TwCanBus { id, data -> onCanMessage(id, data) }
            can = c
            try { c.start() } catch (t: Throwable) { }
        }
        if (!logRequested) {
            logRequested = true
            handler.post(statusTick)
        }
    }

    private val statusTick = object : Runnable {
        override fun run() {
            sendBroadcast(
                Intent(ACTION_CAN_STATUS).setPackage(packageName)
                    .putExtra(EXTRA_STATUS, statusText())
                    .putExtra(EXTRA_HISTORY, synchronized(canLast) { canChanges.joinToString("\n") })
            )
            handler.postDelayed(this, 800)
        }
    }

    private fun onCanMessage(id: Int, data: IntArray) {
        synchronized(canLast) {
            val old = canLast[id]
            canCounts[id] = (canCounts[id] ?: 0) + 1
            if (old == null || !old.contentEquals(data)) {
                canLast[id] = data
                canChanges.addLast(
                    time.format(Date()) + "  " + idText(id) + "  " +
                        (old?.let { hex(it) + "  →  " } ?: "") + hex(data)
                )
                while (canChanges.size > 400) canChanges.removeFirst()
            }
        }
    }

    private fun idText(id: Int) = String.format("0x%04X", id and 0xFFFF)

    private fun hex(v: IntArray) = v.joinToString(" ") { String.format("%02X", it) }

    private fun statusText(): String {
        val sb = StringBuilder()
        sb.append("Servicio de datos del coche (com.tw.carinfoservice):\n")
        val c = car
        if (c == null) {
            sb.append("  no iniciado").append(startError?.let { " ($it)" } ?: "").append('\n')
        } else {
            sb.append("  conexión: ").append(if (!c.bindOk) "no encontrado" else if (c.serviceConnected) "conectado" else "esperando…").append('\n')
            sb.append("  avisos recibidos: ${c.callbackCount}")
            if (c.callbackCount > 0) sb.append(" (último código ${c.lastCallbackCode})")
            sb.append('\n')
            c.lastError?.let { sb.append("  error: ").append(it).append('\n') }
            val d = c.snapshot
            sb.append("  aceite=${d.oilWarning} puertas=${d.doorFrontLeft}/${d.doorFrontRight}/${d.doorRearLeft}/${d.doorRearRight}/${d.boot}")
            sb.append(" temp=${d.ambientTemp} comb=${d.fuel}\n")
        }
        sb.append("\nBus de la pantalla (TWUtil): ").append(can?.status ?: "sin iniciar").append('\n')
        synchronized(canLast) {
            sb.append("Mensajes distintos: ${canLast.size}\n\n")
            for ((id, v) in canLast) {
                sb.append(idText(id)).append(" ×").append(canCounts[id] ?: 0).append(":  ").append(hex(v)).append('\n')
            }
            if (canChanges.isNotEmpty()) {
                sb.append("\nÚltimos cambios:\n")
                canChanges.toList().takeLast(40).asReversed().forEach { sb.append(it).append('\n') }
            }
        }
        return sb.toString()
    }

    companion object {
        const val ACTION_CAR_DATA = "es.nando.obdinsignia.CAR_DATA"
        const val ACTION_CAN_STATUS = "es.nando.obdinsignia.CAN_STATUS"
        const val ACTION_START_LOG = "es.nando.obdinsignia.CAN_START_LOG"
        const val EXTRA_STATUS = "status"
        const val EXTRA_HISTORY = "history"
    }
}
