package es.nando.obdinsignia

import android.os.Handler
import android.os.Looper
import android.os.Message

/**
 * Mensajes de la caja CANbus en pantallas TopWay, a través de la clase del sistema
 * android.tw.john.TWUtil (no existe en otros dispositivos: se usa por reflexión).
 * Cada mensaje llega con un identificador (msg.what, ej. 0x505 = puertas) y sus datos.
 */
class TwCanBus(private val onMessage: (id: Int, data: IntArray) -> Unit) {

    @Volatile var status: String = "sin iniciar"
        private set

    private var tw: Any? = null
    private var twClass: Class<*>? = null

    private val handler = Handler(Looper.getMainLooper()) { msg ->
        try {
            onMessage(msg.what, flatten(msg))
        } catch (e: Exception) {
            // mensaje con un formato inesperado: se ignora
        }
        true
    }

    fun start(): Boolean {
        return try {
            val cls = Class.forName("android.tw.john.TWUtil")
            val obj = cls.getConstructor().newInstance()
            val ids = IDS.map { it.toShort() }
            val openResult = cls.getMethod("open", ShortArray::class.java).invoke(obj, ids.toShortArray())
            cls.getMethod("start").invoke(obj)
            cls.getMethod("addHandler", String::class.java, Handler::class.java).invoke(obj, TAG, handler)
            tw = obj
            twClass = cls
            status = "conectado (open = $openResult)"
            true
        } catch (e: ClassNotFoundException) {
            status = "no disponible (no es una pantalla TopWay)"
            false
        } catch (e: Throwable) {
            status = "error: ${(e.cause ?: e).javaClass.simpleName}: ${(e.cause ?: e).message}"
            false
        }
    }

    fun stop() {
        val cls = twClass ?: return
        val obj = tw ?: return
        try { cls.getMethod("removeHandler", String::class.java).invoke(obj, TAG) } catch (e: Throwable) { }
        try { cls.getMethod("stop").invoke(obj) } catch (e: Throwable) { }
        try { cls.getMethod("close").invoke(obj) } catch (e: Throwable) { }
        tw = null
    }

    /** Junta arg1, arg2 y el contenido de obj en una lista de números para poder compararlos. */
    private fun flatten(msg: Message): IntArray {
        val out = mutableListOf(msg.arg1, msg.arg2)
        when (val o = msg.obj) {
            is ByteArray -> o.forEach { out.add(it.toInt() and 0xFF) }
            is IntArray -> o.forEach { out.add(it) }
            is ShortArray -> o.forEach { out.add(it.toInt()) }
            is Int -> out.add(o)
            is String -> o.forEach { out.add(it.code) }
            null -> Unit
            else -> out.add(o.hashCode())
        }
        return out.toIntArray()
    }

    companion object {
        private const val TAG = "nando_obd2"
        /**
         * Mensajes que se piden: los mismos que usa el launcher de la pantalla
         * (0x501 Opel/GM, 0x505 puertas, 0x506 volante, 0x507/0x50E/0x8507 radar,
         * 0x508 temperatura, 0x50B velocidad, 0x50C tensión).
         * Pedir muchos de golpe hacía que la app se cerrara.
         */
        private val IDS = listOf(0x0501, 0x0505, 0x0506, 0x0507, 0x0508, 0x050B, 0x050C, 0x050E, 0x8507)
    }
}
