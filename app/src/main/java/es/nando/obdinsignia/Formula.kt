package es.nando.obdinsignia

/**
 * Evaluador sencillo de fórmulas estilo Torque:
 * números, + - * /, paréntesis y las variables A..H (bytes de la respuesta).
 * Ejemplo: (A*256+B)/100
 * También RAW(bit, nº de bits), RAWL, SRAW y SRAWL para los perfiles de OBDb.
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

    /** Extrae [len] bits desde el bit [bix] (el 0 es el más alto del primer byte), como OBDb. */
    private fun bits(bix: Int, len: Int, lsbFirst: Boolean, signed: Boolean): Double {
        if (len !in 1..32 || bix < 0) throw IllegalArgumentException("bits no válidos")
        if ((bix + len + 7) / 8 > vars.size) throw IllegalArgumentException("la respuesta es más corta")
        val data = vars.copyOf()
        if (lsbFirst && len > 8) {
            val start = bix / 8
            val n = (len + 7) / 8
            for (k in 0 until n) data[start + k] = vars[start + n - 1 - k]
        }
        var r = 0L
        for (i in bix until bix + len) {
            if ((data[i / 8] shr (7 - i % 8)) and 1 == 1) r = r or (1L shl (bix + len - i - 1))
        }
        if (signed && (r shr (len - 1)) and 1L == 1L) r -= 1L shl len
        return r.toDouble()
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
                    // Bits de la respuesta, como los describe OBDb: RAW(bit inicial, nº de bits); RAWL con los
                    // bytes al revés (el byte bajo primero); SRAW/SRAWL con signo
                    word == "RAW" || word == "RAWL" || word == "SRAW" || word == "SRAWL" -> {
                        skipWs()
                        if (pos >= text.length || text[pos] != '(') throw IllegalArgumentException("falta '(' tras $word")
                        pos++
                        val bix = expr().toInt()
                        skipWs()
                        if (pos >= text.length || text[pos] != ',') throw IllegalArgumentException("falta ',' en $word")
                        pos++
                        val len = expr().toInt()
                        skipWs()
                        if (pos >= text.length || text[pos] != ')') throw IllegalArgumentException("falta ')'")
                        pos++
                        bits(bix, len, word.endsWith("L"), word.startsWith("S"))
                    }
                    else -> throw IllegalArgumentException("función no admitida '$word'")
                }
            }
            else -> throw IllegalArgumentException("carácter no válido '$c'")
        }
    }
}
