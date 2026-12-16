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

    // Datos de las dos vías: servicio com.tw.carinfoservice y mensajes de la caja (TWUtil)
    private var serviceData = TopWayCar.CarData()
    private var canData = TopWayCar.CarData()

    private val canLast = LinkedHashMap<Int, IntArray>()
    private val canCounts = HashMap<Int, Int>()
    private val canChanges = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val commands = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_START_LOG -> startLog()
                ACTION_MARK -> addMark(intent.getStringExtra(EXTRA_MARK).orEmpty())
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        CrashReports.install(this, "canbus")
        ContextCompat.registerReceiver(this, commands, IntentFilter(ACTION_START_LOG).apply { addAction(ACTION_MARK) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val c = TopWayCar(this) { d ->
                handler.post {
                    serviceData = d
                    publish()
                }
            }
            car = c
            c.start()
        } catch (t: Throwable) {
            startError = "${t.javaClass.simpleName}: ${t.message}"
        }
        // Mensajes directos de la caja CANbus (como el launcher de la pantalla)
        try {
            val bus = TwCanBus { id, a1, a2, bytes -> onCanMessage(id, a1, a2, bytes) }
            can = bus
            bus.start()
        } catch (t: Throwable) {
            startError = (startError?.let { "$it; " } ?: "") + "TWUtil: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** Junta las dos fuentes (lo que llega por la caja directamente tiene prioridad) y lo envía a la app. */
    private fun publish() {
        val a = serviceData
        val b = canData
        val merged = a.copy(
            connected = a.connected || b.connected,
            doorFrontLeft = b.doorFrontLeft ?: a.doorFrontLeft,
            doorFrontRight = b.doorFrontRight ?: a.doorFrontRight,
            doorRearLeft = b.doorRearLeft ?: a.doorRearLeft,
            doorRearRight = b.doorRearRight ?: a.doorRearRight,
            boot = b.boot ?: a.boot,
            hood = b.hood ?: a.hood,
            headlight = b.headlight ?: a.headlight,
            blinkLeft = b.blinkLeft ?: a.blinkLeft,
            blinkRight = b.blinkRight ?: a.blinkRight,
            ambientTemp = b.ambientTemp ?: a.ambientTemp,
            speed = b.speed ?: a.speed,
            volt = b.volt ?: a.volt
        )
        sendBroadcast(Intent(ACTION_CAR_DATA).setPackage(packageName).putExtras(merged.toBundle()))
    }

    /** Traduce los mensajes de la caja al estado del coche (formato de las cajas en pantallas TopWay). */
    private fun decode(id: Int, arg1: Int, arg2: Int, b: IntArray) {
        fun signed(v: Int) = if (v >= 128) v - 256 else v
        when (id) {
            TwCanBus.MSG_DOORS -> if (b.isNotEmpty()) {
                val d = b[0]
                canData = canData.copy(
                    connected = true,
                    doorFrontLeft = (d and 0x40) != 0,
                    doorFrontRight = (d and 0x80) != 0,
                    doorRearLeft = (d and 0x10) != 0,
                    doorRearRight = (d and 0x20) != 0,
                    boot = (d and 0x08) != 0,
                    hood = (d and 0x04) != 0
                )
            }
            TwCanBus.MSG_TEMP -> if (b.size > 1) {
                val t = signed(b[1])
                if (t in -39..79) canData = canData.copy(connected = true, ambientTemp = t.toFloat())
            }
            TwCanBus.MSG_SPEED -> {
                if (arg1 in 0..300) canData = canData.copy(connected = true, speed = arg1)
            }
            TwCanBus.MSG_VOLT -> if (arg1 == 0 && b.size > 1 && (b[0] and 0x80) == 0) {
                // Tensión ×100 (dos decimales): llega cada ~10 s
                val v = ((b[0] and 0x7F) * 256 + b[1]) * 0.01f
                if (v in 5f..20f) {
                    preciseVoltAt = System.currentTimeMillis()
                    canData = canData.copy(connected = true, volt = v)
                }
            }
            TwCanBus.MSG_GM -> when (arg1) {
                // Luces de cruce/posición: byte 0, bit 7
                0x04 -> if (b.isNotEmpty()) canData = canData.copy(connected = true, headlight = (b[0] and 0x80) != 0)
                // Sensores de aparcamiento: solo llegan con la marcha atrás metida
                0x22, 0x23 -> {
                    lastReverseAt = System.currentTimeMillis()
                    if (canData.reverse != true) canData = canData.copy(connected = true, reverse = true)
                }
                // RPM (bytes 0-1) y velocidad en km/h (byte 4)
                0x32 -> if (b.size > 4) {
                    val rpm = b[0] * 256 + b[1]
                    canData = canData.copy(
                        connected = true,
                        rpm = if (rpm in 0..8000) rpm else canData.rpm,
                        speed = if (b[4] in 0..250) b[4] else canData.speed
                    )
                    checkReverseEnded()
                }
                0x31 -> if (b.size > 2) {
                    // Intermitentes: byte 3, bit 7 izquierdo y bit 6 derecho
                    if (b.size > 3) canData = canData.copy(
                        connected = true,
                        blinkLeft = (b[3] and 0x80) != 0,
                        blinkRight = (b[3] and 0x40) != 0
                    )
                    val t = signed(b[2])
                    if (t in -39..79) canData = canData.copy(connected = true, ambientTemp = t.toFloat())
                    // Tensión con un decimal: solo si la caja no manda la precisa (0x50C)
                    if (b[1] > 50 && System.currentTimeMillis() - preciseVoltAt > 30_000) {
                        canData = canData.copy(volt = b[1] / 10f)
                    }
                    // Cuentakilómetros: bytes 5-7
                    if (b.size > 7) {
                        val km = b[5] * 65536 + b[6] * 256 + b[7]
                        if (km in 1..2_000_000) canData = canData.copy(totalKm = km.toFloat())
                    }
                    checkReverseEnded()
                }
            }
            else -> return
        }
        publish()
    }

    /** Marcha atrás quitada: dejan de llegar los mensajes de los sensores de aparcamiento. */
    private var lastReverseAt = 0L
    private var preciseVoltAt = 0L
    private fun checkReverseEnded() {
        if (canData.reverse == true && System.currentTimeMillis() - lastReverseAt > 1500) {
            canData = canData.copy(reverse = false)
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

    /** Marca escrita por el usuario (p. ej. «4 intermitentes ON») para encontrarla luego en el registro. */
    private fun addMark(text: String) {
        if (text.isBlank()) return
        synchronized(canLast) {
            canChanges.addLast("${time.format(Date())}  ========== $text ==========")
            while (canChanges.size > MAX_CHANGES) canChanges.removeFirst()
        }
    }

    private fun startLog() {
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

    private fun onCanMessage(id: Int, arg1: Int, arg2: Int, bytes: IntArray) {
        try { decode(id, arg1, arg2, bytes) } catch (e: Exception) { }
        val data = intArrayOf(arg1, arg2) + bytes
        synchronized(canLast) {
            val old = canLast[id]
            canCounts[id] = (canCounts[id] ?: 0) + 1
            if (old == null || !old.contentEquals(data)) {
                canLast[id] = data
                canChanges.addLast(
                    time.format(Date()) + "  " + idText(id) + "  " +
                        (old?.let { hex(it) + "  →  " } ?: "") + hex(data)
                )
                while (canChanges.size > MAX_CHANGES) canChanges.removeFirst()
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
        sb.append("\nBus de la pantalla (TWUtil): ").append(can?.status ?: "sin iniciar")
            .append(" · mensajes: ").append(can?.messages ?: 0).append('\n')
        val m = canData
        sb.append("  puertas=${m.doorFrontLeft}/${m.doorFrontRight}/${m.doorRearLeft}/${m.doorRearRight}/${m.boot}/${m.hood}")
            .append(" temp=${m.ambientTemp} vel=${m.speed} volt=${m.volt}\n")
        sb.append("  (en el registro: arg1 arg2 y después los bytes)\n")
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
        const val ACTION_MARK = "es.nando.obdinsignia.CAN_MARK"
        const val EXTRA_MARK = "mark"
        private const val MAX_CHANGES = 1000
        const val EXTRA_STATUS = "status"
        const val EXTRA_HISTORY = "history"
    }
}
