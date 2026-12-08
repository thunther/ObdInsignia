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

    private fun byteIndex(ch: Char): Int {
        val u = ch.uppercaseChar()
        if (u !in 'A'..'H') throw IllegalArgumentException("byte no válido '$ch' (usa A…H)")
        return u - 'A'
    }

    private fun byteValue(i: Int): Int {
        if (i >= vars.size) throw IllegalArgumentException("la respuesta no trae el byte ${'A' + i}")
        return vars[i]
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
            // Bit de un byte, estilo Torque: {A:7}
            c == '{' -> {
                pos++
                skipWs()
                val i = byteIndex(text.getOrNull(pos) ?: ' ')
                pos++
                skipWs()
                if (pos >= text.length || text[pos] != ':') throw IllegalArgumentException("falta ':' en {byte:bit}")
                pos++
                val start = pos
                while (pos < text.length && text[pos].isDigit()) pos++
                val bit = text.substring(start, pos).toIntOrNull() ?: throw IllegalArgumentException("bit no válido")
                skipWs()
                if (pos >= text.length || text[pos] != '}') throw IllegalArgumentException("falta '}'")
                pos++
                ((byteValue(i) shr bit) and 1).toDouble()
            }
            c.isLetter() -> {
                val start = pos
                while (pos < text.length && text[pos].isLetter()) pos++
                val word = text.substring(start, pos).uppercase()
                when {
                    word.length == 1 -> byteValue(byteIndex(word[0])).toDouble()
                    // Signed(A): byte con signo (-128…127)
                    word == "SIGNED" -> {
                        skipWs()
                        if (pos >= text.length || text[pos] != '(') throw IllegalArgumentException("falta '(' tras SIGNED")
                        pos++
                        val v = expr()
                        skipWs()
                        if (pos >= text.length || text[pos] != ')') throw IllegalArgumentException("falta ')'")
                        pos++
                        if (v >= 128) v - 256 else v
                    }
                    else -> throw IllegalArgumentException("función no admitida '$word'")
                }
            }
            else -> throw IllegalArgumentException("carácter no válido '$c'")
        }
    }
}
