package es.nando.obdinsignia

/** Mensajes de temperatura del motor: 6 por estado, elegidos al azar para no repetir siempre lo mismo. */
object TempMessages {

    /** Textos pequeños de la casilla del refrigerante: estados 0 (<50), 1 (50–59), 2 (60–69), 3 (70–85) */
    private val HINTS = listOf(
        listOf(
            "Dale suave, que estoy frío",
            "Despacito, que aún me estoy despertando",
            "Sin acelerones, que estoy congelado",
            "Mimitos al pedal, que estoy frío",
            "Tranqui, el aceite todavía está espeso",
            "Calentando motores… literalmente"
        ),
        listOf(
            "Ya estoy templado, sigue suave",
            "Voy entrando en calor, paciencia",
            "Templadito, pero aún no me aprietes",
            "Casi listo, un poquito más suave",
            "Me estoy desperezando, sigue así",
            "Templando… no me pidas carreras todavía"
        ),
        listOf(
            "Ya empiezas a tener calefacción",
            "Pon la calefacción, que ya calienta",
            "Ya hay aire calentito para ti",
            "La calefacción ya funciona, ¡disfrútala!",
            "Casi en mi punto, y con calefacción",
            "Calorcito disponible en el habitáculo"
        ),
        listOf(
            "Temperatura óptima para circular en cualquier régimen",
            "En mi punto: ya puedes darle",
            "Motor a temperatura, todo en orden",
            "Listo para lo que haga falta",
            "Temperatura perfecta, ¡a disfrutar!",
            "Caliente y feliz, cualquier régimen vale"
        )
    )

    /** Avisos flotantes (título, texto): estados 0 frío, 1 templando, 2 óptima. %d = temperatura */
    private val POPUPS = listOf(
        listOf(
            "Dale suave, que estoy frío" to "Refrigerante a %d °C · nada de acelerones todavía",
            "Estoy helado" to "Refrigerante a %d °C · trátame con cariño unos minutos",
            "Aún me estoy despertando" to "Refrigerante a %d °C · conduce suave hasta que coja temperatura",
            "Brrr, qué frío" to "Refrigerante a %d °C · sin pasar de 2.000 rpm, por favor",
            "Motor en modo pingüino" to "Refrigerante a %d °C · el aceite aún está espeso",
            "Paciencia, que arranco frío" to "Refrigerante a %d °C · los acelerones ahora desgastan más"
        ),
        listOf(
            "Me estoy templando" to "Refrigerante a %d °C · sigue suave un poquito más",
            "Entrando en calor" to "Refrigerante a %d °C · ya queda menos",
            "Templadito" to "Refrigerante a %d °C · aguanta un poco antes de apretar",
            "Voy cogiendo temperatura" to "Refrigerante a %d °C · casi listo",
            "Medio despierto" to "Refrigerante a %d °C · todavía suave, gracias",
            "Calentando el ambiente" to "Refrigerante a %d °C · la calefacción ya empieza a notarse"
        ),
        listOf(
            "¡Temperatura óptima!" to "Refrigerante a %d °C · ya puedes circular en cualquier régimen",
            "¡En mi punto!" to "Refrigerante a %d °C · ya puedes darle",
            "Listo para todo" to "Refrigerante a %d °C · motor a temperatura de trabajo",
            "Ya estoy caliente" to "Refrigerante a %d °C · todo en orden",
            "Motor a punto" to "Refrigerante a %d °C · disfruta del viaje",
            "¡Ahora sí!" to "Refrigerante a %d °C · temperatura perfecta"
        )
    )

    private val chosenHint = mutableMapOf<Int, String>()

    /** Texto de la casilla. Se elige al azar al entrar en cada estado y se mantiene mientras dure. */
    fun hint(t: Double?): String? {
        val stage = when {
            t == null -> return null
            t < 50 -> 0
            t < 60 -> 1
            t < 70 -> 2
            t <= 85 -> 3
            else -> return null
        }
        // al cambiar de estado se olvidan los demás, para que la próxima vez salga otro mensaje
        chosenHint.keys.retainAll(setOf(stage))
        return chosenHint.getOrPut(stage) { HINTS[stage].random() }
    }

    /** Aviso flotante al azar para el estado 0, 1 o 2. */
    fun popup(stage: Int, temp: Int): Pair<String, String> {
        val (title, text) = POPUPS[stage].random()
        return title to text.format(temp)
    }
}
