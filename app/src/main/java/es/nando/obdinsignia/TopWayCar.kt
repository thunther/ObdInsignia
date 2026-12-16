package es.nando.obdinsignia

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel

/**
 * Datos del CANbus que da el servicio del sistema de las pantallas TopWay (TS10/TS18):
 * com.tw.carinfoservice. Es la caja CANbus de la pantalla (bus de confort del coche),
 * no el vLinker. En otros dispositivos el servicio no existe y esto no hace nada.
 *
 * Interfaz (AIDL) del servicio: com.tw.carinfoservice.CarServiceAidl, con avisos
 * en com.tw.carinfoservice.CarServiceCallBack.
 */
class TopWayCar(private val ctx: Context, private val onChange: (CarData) -> Unit) {

    /** Último estado conocido. null = el coche no lo ha informado. */
    data class CarData(
        val connected: Boolean = false,
        val oilWarning: Boolean? = null,
        val doorFrontLeft: Boolean? = null,
        val doorFrontRight: Boolean? = null,
        val doorRearLeft: Boolean? = null,
        val doorRearRight: Boolean? = null,
        val boot: Boolean? = null,
        val hood: Boolean? = null,
        val headlight: Boolean? = null,
        val blinkLeft: Boolean? = null,
        val blinkRight: Boolean? = null,
        val reverse: Boolean? = null,
        val handbrake: Boolean? = null,
        val driverBelt: Boolean? = null,
        val passengerBelt: Boolean? = null,
        val washerWarning: Boolean? = null,
        val voltageWarning: Boolean? = null,
        val speed: Int? = null,
        val ambientTemp: Float? = null,
        val fuel: Float? = null,
        val fuelUnit: String = "",
        val totalKm: Float? = null,
        val instantConsumption: Float? = null,
        val instantConsumptionUnit: String = "",
        val avgConsumption: Float? = null,
        val avgConsumptionUnit: String = "",
        val volt: Float? = null,
        val rpm: Int? = null
    ) {
        /** Para enviar los datos del proceso ":canbus" a la app principal. */
        fun toBundle(): Bundle = Bundle().apply {
            putBoolean("connected", connected)
            putFlag("oil", oilWarning)
            putFlag("dfl", doorFrontLeft); putFlag("dfr", doorFrontRight)
            putFlag("drl", doorRearLeft); putFlag("drr", doorRearRight); putFlag("boot", boot); putFlag("hood", hood); putFlag("hl", headlight); putFlag("bl", blinkLeft); putFlag("br", blinkRight)
            putFlag("rev", reverse); putFlag("hb", handbrake)
            putFlag("belt1", driverBelt); putFlag("belt2", passengerBelt)
            putFlag("wash", washerWarning); putFlag("volt", voltageWarning)
            putInt("speed", speed ?: Int.MIN_VALUE)
            putFloat("temp", ambientTemp ?: Float.NaN)
            putFloat("fuel", fuel ?: Float.NaN); putString("fuelU", fuelUnit)
            putFloat("km", totalKm ?: Float.NaN)
            putFloat("cons", instantConsumption ?: Float.NaN); putString("consU", instantConsumptionUnit)
            putFloat("avg", avgConsumption ?: Float.NaN); putString("avgU", avgConsumptionUnit)
            putFloat("volt", volt ?: Float.NaN)
            putInt("rpm", rpm ?: Int.MIN_VALUE)
        }

        companion object {
            private fun Bundle.putFlag(key: String, v: Boolean?) = putInt(key, if (v == null) -1 else if (v) 1 else 0)
            private fun Bundle.flag(key: String): Boolean? = when (getInt(key, -1)) { 1 -> true; 0 -> false; else -> null }
            private fun Bundle.num(key: String): Float? = getFloat(key, Float.NaN).takeIf { !it.isNaN() }

            fun fromBundle(b: Bundle) = CarData(
                connected = b.getBoolean("connected"),
                oilWarning = b.flag("oil"),
                doorFrontLeft = b.flag("dfl"), doorFrontRight = b.flag("dfr"),
                doorRearLeft = b.flag("drl"), doorRearRight = b.flag("drr"), boot = b.flag("boot"), hood = b.flag("hood"), headlight = b.flag("hl"), blinkLeft = b.flag("bl"), blinkRight = b.flag("br"),
                reverse = b.flag("rev"), handbrake = b.flag("hb"),
                driverBelt = b.flag("belt1"), passengerBelt = b.flag("belt2"),
                washerWarning = b.flag("wash"), voltageWarning = b.flag("volt"),
                speed = b.getInt("speed", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
                ambientTemp = b.num("temp"),
                fuel = b.num("fuel"), fuelUnit = b.getString("fuelU").orEmpty(),
                totalKm = b.num("km"),
                instantConsumption = b.num("cons"), instantConsumptionUnit = b.getString("consU").orEmpty(),
                avgConsumption = b.num("avg"), avgConsumptionUnit = b.getString("avgU").orEmpty(),
                volt = b.num("volt"),
                rpm = b.getInt("rpm", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
            )
        }
    }

    @Volatile private var data = CarData()

    // Diagnóstico (se ve en "Registro CAN de la pantalla")
    @Volatile var bindOk = false
        private set
    @Volatile var serviceConnected = false
        private set
    @Volatile var callbackCount = 0
        private set
    @Volatile var lastCallbackCode = 0
        private set
    @Volatile var lastError: String? = null
        private set
    val snapshot: CarData get() = data
    @Volatile private var remote: IBinder? = null
    private var bound = false
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private fun update(change: (CarData) -> CarData) {
        synchronized(this) { data = change(data) }
        onChange(data)
    }

    /** Intenta conectar. false si esta pantalla no tiene el servicio TopWay. */
    fun start(): Boolean {
        val intent = Intent(BIND_ACTION).setPackage(SERVICE_PACKAGE)
        bound = try {
            ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            false
        }
        bindOk = bound
        if (!bound) return false
        thread = HandlerThread("topway").also { it.start() }
        handler = Handler(thread!!.looper)
        return true
    }

    fun stop() {
        handler?.removeCallbacksAndMessages(null)
        remote?.let { r -> try { call(r, TX_UNREGISTER) { it.writeStrongBinder(callback) }.recycle() } catch (e: Exception) { } }
        if (bound) try { ctx.unbindService(connection) } catch (e: Exception) { }
        bound = false
        remote = null
        thread?.quitSafely()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remote = service
            serviceConnected = true
            update { it.copy(connected = true) }
            handler?.post {
                val r = remote ?: return@post
                try {
                    call(r, TX_REGISTER) { it.writeStrongBinder(callback) }.recycle()
                    call(r, TX_REQUEST_DATA) { }.recycle()
                } catch (e: Exception) {
                    // algunas versiones no admiten avisos: nos quedamos con las consultas periódicas
                    lastError = "registro de avisos: ${e.javaClass.simpleName}: ${e.message}"
                }
                pollLoop()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            serviceConnected = false
            update { CarData(connected = false) }
        }
    }

    /** Consulta cada pocos segundos los estados importantes, por si no llegan avisos. */
    private fun pollLoop() {
        val r = remote ?: return
        try {
            val oil = getInt(r, TX_GET_OIL_WARNING)
            val rev = getInt(r, TX_GET_CAR_REVERSE)
            val hb = getInt(r, TX_GET_HANDBRAKE)
            val db = getInt(r, TX_GET_DRIVER_BELT)
            val pb = getInt(r, TX_GET_PASSENGER_BELT)
            val wash = getInt(r, TX_GET_WASHER_WARNING)
            val volt = getInt(r, TX_GET_VOLTAGE_WARNING)
            val fuel = getFloat(r, TX_GET_OIL_VOLUME)
            update {
                it.copy(
                    oilWarning = oil?.let { v -> v != 0 } ?: it.oilWarning,
                    reverse = rev?.let { v -> v != 0 } ?: it.reverse,
                    handbrake = hb?.let { v -> v != 0 } ?: it.handbrake,
                    driverBelt = db?.let { v -> v != 0 } ?: it.driverBelt,
                    passengerBelt = pb?.let { v -> v != 0 } ?: it.passengerBelt,
                    washerWarning = wash?.let { v -> v != 0 } ?: it.washerWarning,
                    voltageWarning = volt?.let { v -> v != 0 } ?: it.voltageWarning,
                    fuel = fuel ?: it.fuel
                )
            }
        } catch (e: Exception) {
            // servicio ocupado o reiniciándose: se reintenta en la siguiente vuelta
            lastError = "consulta: ${e.javaClass.simpleName}: ${e.message}"
        }
        handler?.postDelayed({ pollLoop() }, POLL_MS)
    }

    // ---------------------------------------------------------------- Llamadas al servicio

    private fun call(r: IBinder, code: Int, args: (Parcel) -> Unit): Parcel {
        val d = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            d.writeInterfaceToken(AIDL_DESCRIPTOR)
            args(d)
            r.transact(code, d, reply, 0)
            reply.readException()
            return reply
        } catch (e: Exception) {
            reply.recycle()
            throw e
        } finally {
            d.recycle()
        }
    }

    private fun getInt(r: IBinder, code: Int): Int? = try {
        val reply = call(r, code) { }
        try { reply.readInt() } finally { reply.recycle() }
    } catch (e: Exception) {
        null
    }

    private fun getFloat(r: IBinder, code: Int): Float? = try {
        val reply = call(r, code) { }
        try { reply.readFloat() } finally { reply.recycle() }
    } catch (e: Exception) {
        null
    }

    // ---------------------------------------------------------------- Avisos que manda la pantalla

    private val callback = object : Binder() {
        override fun onTransact(code: Int, d: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply?.writeString(CALLBACK_DESCRIPTOR)
                return true
            }
            callbackCount++
            lastCallbackCode = code
            try {
                d.enforceInterface(CALLBACK_DESCRIPTOR)
                fun flag() = d.readInt() != 0
                when (code) {
                    CB_OIL_WARNING -> { val v = flag(); update { it.copy(oilWarning = v) } }
                    CB_LEFT_FRONT_DOOR -> { val v = flag(); update { it.copy(doorFrontLeft = v) } }
                    CB_RIGHT_FRONT_DOOR -> { val v = flag(); update { it.copy(doorFrontRight = v) } }
                    CB_LEFT_REAR_DOOR -> { val v = flag(); update { it.copy(doorRearLeft = v) } }
                    CB_RIGHT_REAR_DOOR -> { val v = flag(); update { it.copy(doorRearRight = v) } }
                    CB_BACK_DOOR -> { val v = flag(); update { it.copy(boot = v) } }
                    CB_CAR_REVERSE -> { val v = flag(); update { it.copy(reverse = v) } }
                    CB_HANDBRAKE -> { val v = flag(); update { it.copy(handbrake = v) } }
                    CB_DRIVER_BELT -> { val v = flag(); update { it.copy(driverBelt = v) } }
                    CB_PASSENGER_BELT -> { val v = flag(); update { it.copy(passengerBelt = v) } }
                    CB_WASHER_WARNING -> { val v = flag(); update { it.copy(washerWarning = v) } }
                    CB_VOLTAGE_WARNING -> { val v = flag(); update { it.copy(voltageWarning = v) } }
                    CB_SPEED -> { val v = d.readInt(); update { it.copy(speed = v) } }
                    CB_AMBIENT_TEMP -> { val v = d.readFloat(); update { it.copy(ambientTemp = v) } }
                    CB_OIL_VOLUME -> {
                        val v = d.readFloat(); val u = d.readString().orEmpty()
                        update { it.copy(fuel = v, fuelUnit = u) }
                    }
                    CB_TOTAL_MILEAGE -> { val v = d.readFloat(); update { it.copy(totalKm = v) } }
                    CB_INSTANT_FUEL -> {
                        val v = d.readFloat(); val u = d.readString().orEmpty()
                        update { it.copy(instantConsumption = v, instantConsumptionUnit = u) }
                    }
                    CB_AVERAGE_FUEL -> {
                        val v = d.readFloat(); val u = d.readString().orEmpty()
                        update { it.copy(avgConsumption = v, avgConsumptionUnit = u) }
                    }
                    else -> { /* otros avisos que no usamos */ }
                }
                reply?.writeNoException()
            } catch (e: Exception) {
                // dato con formato inesperado: se ignora
            }
            return true
        }
    }

    companion object {
        private const val SERVICE_PACKAGE = "com.tw.carinfoservice"
        private const val BIND_ACTION = "com.tw.carinfoservice.CarService.Bind"
        private const val AIDL_DESCRIPTOR = "com.tw.carinfoservice.CarServiceAidl"
        private const val CALLBACK_DESCRIPTOR = "com.tw.carinfoservice.CarServiceCallBack"
        private const val POLL_MS = 3000L

        // Consultas (CarServiceAidl)
        private const val TX_REGISTER = 1
        private const val TX_UNREGISTER = 2
        private const val TX_REQUEST_DATA = 3
        private const val TX_GET_DRIVER_BELT = 12
        private const val TX_GET_PASSENGER_BELT = 13
        private const val TX_GET_HANDBRAKE = 14
        private const val TX_GET_OIL_VOLUME = 23
        private const val TX_GET_VOLTAGE_WARNING = 26
        private const val TX_GET_CAR_REVERSE = 27
        private const val TX_GET_OIL_WARNING = 45
        private const val TX_GET_WASHER_WARNING = 57

        // Avisos (CarServiceCallBack)
        private const val CB_TOTAL_MILEAGE = 4
        private const val CB_AVERAGE_FUEL = 6
        private const val CB_INSTANT_FUEL = 7
        private const val CB_DRIVER_BELT = 9
        private const val CB_PASSENGER_BELT = 10
        private const val CB_HANDBRAKE = 11
        private const val CB_SPEED = 15
        private const val CB_AMBIENT_TEMP = 18
        private const val CB_OIL_VOLUME = 20
        private const val CB_VOLTAGE_WARNING = 23
        private const val CB_CAR_REVERSE = 24
        private const val CB_LEFT_FRONT_DOOR = 25
        private const val CB_RIGHT_FRONT_DOOR = 26
        private const val CB_BACK_DOOR = 27
        private const val CB_OIL_WARNING = 48
        private const val CB_WASHER_WARNING = 58
        private const val CB_LEFT_REAR_DOOR = 65
        private const val CB_RIGHT_REAR_DOOR = 66
    }
}
