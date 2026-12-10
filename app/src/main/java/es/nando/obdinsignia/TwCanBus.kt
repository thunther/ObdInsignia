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
            val ids = (IDS_FROM..IDS_TO).map { it.toShort() } + (EXTRA_FROM..EXTRA_TO).map { it.toShort() }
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
        private const val IDS_FROM = 0x0500
        private const val IDS_TO = 0x05FF
        private const val EXTRA_FROM = 0x8500
        private const val EXTRA_TO = 0x850F
    }
}
