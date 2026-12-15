package es.nando.obdinsignia

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock

/**
 * Mensajes de la caja CANbus en pantallas TopWay, a través de la clase del sistema
 * android.tw.john.TWUtil (solo existe en esas pantallas: se usa por reflexión).
 *
 * Se conecta igual que el launcher de la pantalla:
 *  - new TWUtil(1), open(ids) debe devolver 0, start() y addHandler().
 *  - Cada pocos segundos pide a la caja los datos de Opel/GM: write(0x501, 0x90, 1, [0x31]) y [0x32].
 *  - Si en 8 s no llega ningún mensaje, vuelve a conectar.
 */
class TwCanBus(
    /** id = msg.what, arg1, arg2 y los bytes de msg.obj (sin signo, 0..255) */
    private val onMessage: (id: Int, arg1: Int, arg2: Int, bytes: IntArray) -> Unit
) {

    @Volatile var status: String = "sin iniciar"
        private set
    @Volatile var messages = 0
        private set

    private var tw: Any? = null
    private var twClass: Class<*>? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastMsgAt = 0L
    private var running = false

    private val handler = Handler(Looper.getMainLooper()) { msg ->
        try {
            lastMsgAt = SystemClock.elapsedRealtime()
            messages++
            onMessage(msg.what and 0xFFFF, msg.arg1, msg.arg2, bytesOf(msg))
        } catch (e: Exception) {
            // mensaje con un formato inesperado: se ignora
        }
        true
    }

    fun start(): Boolean {
        running = true
        val ok = connect()
        main.removeCallbacks(requester)
        main.postDelayed(requester, REQUEST_MS)
        return ok
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        disconnect()
        status = "detenido"
    }

    private fun connect(): Boolean {
        return try {
            val cls = Class.forName("android.tw.john.TWUtil")
            val obj = try {
                cls.getConstructor(Int::class.javaPrimitiveType).newInstance(1)
            } catch (e: NoSuchMethodException) {
                cls.getConstructor().newInstance()
            }
            val ids = IDS.map { it.toShort() }.toShortArray()
            val result = cls.getMethod("open", ShortArray::class.java).invoke(obj, ids) as? Int ?: -1
            if (result != 0) {
                status = "open() devolvió $result (otra app puede estar usando la caja)"
                try { cls.getMethod("close").invoke(obj) } catch (t: Throwable) { }
                return false
            }
            cls.getMethod("start").invoke(obj)
            cls.getMethod("addHandler", String::class.java, Handler::class.java).invoke(obj, TAG, handler)
            tw = obj
            twClass = cls
            lastMsgAt = SystemClock.elapsedRealtime()
            status = "conectado"
            true
        } catch (e: ClassNotFoundException) {
            status = "no disponible (no es una pantalla TopWay)"
            false
        } catch (e: Throwable) {
            val c = e.cause ?: e
            status = "error: ${c.javaClass.simpleName}: ${c.message}"
            false
        }
    }

    private fun disconnect() {
        val cls = twClass ?: return
        val obj = tw ?: return
        try { cls.getMethod("removeHandler", String::class.java).invoke(obj, TAG) } catch (t: Throwable) { }
        try { cls.getMethod("stop").invoke(obj) } catch (t: Throwable) { }
        try { cls.getMethod("close").invoke(obj) } catch (t: Throwable) { }
        tw = null
        twClass = null
    }

    /** Pide a la caja los datos de Opel/GM y reconecta si deja de llegar información. */
    private val requester = object : Runnable {
        override fun run() {
            if (!running) return
            if (tw == null || SystemClock.elapsedRealtime() - lastMsgAt > RECONNECT_MS) {
                disconnect()
                connect()
            }
            requestGm(0x31)
            main.postDelayed({ requestGm(0x32) }, 250)
            main.postDelayed({ requestGm(0x04) }, 500)   // estado de las luces
            main.postDelayed(this, REQUEST_MS)
        }
    }

    private fun requestGm(type: Int) {
        val cls = twClass ?: return
        val obj = tw ?: return
        try {
            cls.getMethod(
                "write",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Any::class.java
            ).invoke(obj, 0x501, 0x90, 1, byteArrayOf(type.toByte()))
        } catch (t: Throwable) {
            // la caja no admite la petición: seguimos con lo que mande por su cuenta
        }
    }

    private fun bytesOf(msg: Message): IntArray =
        (msg.obj as? ByteArray)?.let { a -> IntArray(a.size) { a[it].toInt() and 0xFF } } ?: IntArray(0)

    companion object {
        private const val TAG = "nando_obd2"
        private const val REQUEST_MS = 700L   // a menudo, para captar el parpadeo de los intermitentes
        private const val RECONNECT_MS = 8000L

        /** Los mismos mensajes que pide el launcher de la pantalla */
        private val IDS = listOf(0x0501, 0x0505, 0x0506, 0x0507, 0x0508, 0x050B, 0x050C, 0x050E, 0x8507)

        const val MSG_GM = 0x501
        const val MSG_DOORS = 0x505
        const val MSG_TEMP = 0x508
        const val MSG_SPEED = 0x50B
        const val MSG_VOLT = 0x50C
    }
}
