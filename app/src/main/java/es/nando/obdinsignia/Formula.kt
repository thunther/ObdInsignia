package es.nando.obdinsignia

/**
 * Evaluador sencillo de fórmulas estilo Torque:
 * números, + - * /, paréntesis y las variables A..H (bytes de la respuesta).
 * Ejemplo: (A*256+B)/100
 */
class Formula(private val text: String) {

    private var pos = 0
    private var vars: IntArray = IntArray(0)

    fun eval(bytes: IntArray): Double {
        vars = bytes
        pos = 0
        val v = expr()
        skipWs()
        if (pos < text.length) throw IllegalArgumentException("carácter inesperado '${text[pos]}'")
        return v
    }

    private fun skipWs() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }

    private fun expr(): Double {
        var v = term()
        while (true) {
            skipWs()
            if (pos >= text.length) return v
            when (text[pos]) {
                '+' -> { pos++; v += term() }
                '-' -> { pos++; v -= term() }
                else -> return v
            }
        }
    }

    private fun term(): Double {
        var v = factor()
        while (true) {
            skipWs()
            if (pos >= text.length) return v
            when (text[pos]) {
                '*' -> { pos++; v *= factor() }
                '/' -> { pos++; v /= factor() }
                else -> return v
            }
        }
    }

    private fun factor(): Double {
        skipWs()
        if (pos >= text.length) throw IllegalArgumentException("fórmula incompleta")
        val c = text[pos]
        return when {
            c == '-' -> { pos++; -factor() }
            c == '(' -> {
                pos++
                val v = expr()
                skipWs()
                if (pos >= text.length || text[pos] != ')') throw IllegalArgumentException("falta ')'")
                pos++
                v
            }
            c.isDigit() || c == '.' -> {
                val start = pos
                while (pos < text.length && (text[pos].isDigit() || text[pos] == '.')) pos++
                text.substring(start, pos).toDouble()
            }
            c.uppercaseChar() in 'A'..'H' -> {
                val i = c.uppercaseChar() - 'A'
                pos++
                if (i >= vars.size) throw IllegalArgumentException("la respuesta no trae el byte ${c.uppercaseChar()}")
                vars[i].toDouble()
            }
            else -> throw IllegalArgumentException("carácter no válido '$c'")
        }
    }
}
