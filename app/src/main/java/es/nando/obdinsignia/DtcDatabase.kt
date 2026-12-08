package es.nando.obdinsignia

import android.content.Context

/**
 * Descripciones en español de los códigos de avería genéricos (SAE J2012) y gravedad orientativa.
 * Datos de OpenOBD (https://github.com/Garcy99/OpenOBD, licencia MIT): assets/dtc/.
 */
object DtcDatabase {

    private var descriptions: Map<String, String>? = null
    private var severities: Map<String, Int>? = null

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (descriptions != null) return
        descriptions = readTsv(ctx, "dtc/generic.es.tsv")
        severities = readTsv(ctx, "dtc/severity.tsv").mapNotNull { (k, v) -> v.trim().toIntOrNull()?.let { k to it } }.toMap()
    }

    private fun readTsv(ctx: Context, path: String): Map<String, String> = try {
        ctx.assets.open(path).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { line ->
                    val tab = line.indexOf('\t')
                    if (tab > 0) line.substring(0, tab).trim().uppercase() to line.substring(tab + 1).trim() else null
                }
                .toMap()
        }
    } catch (e: Exception) {
        emptyMap()
    }

    /** Descripción en español, o una descripción general según el tipo de código. */
    fun describe(ctx: Context, code: String): String {
        ensureLoaded(ctx)
        descriptions?.get(code)?.let { return it }
        return generalDescription(code)
    }

    /** 1 = leve, 2 = moderada, 3 = grave, null = sin datos. */
    fun severity(ctx: Context, code: String): Int? {
        ensureLoaded(ctx)
        return severities?.get(code)
    }

    private fun generalDescription(code: String): String {
        if (code.length < 5) return "Código desconocido"
        val manufacturer = when (code[0]) {
            'P' -> code[1] == '1' || (code[1] == '3' && code[2] in '0'..'3')
            else -> code[1] == '1' || code[1] == '2'
        }
        if (manufacturer) return "Código propio del fabricante (Opel/GM)"
        return when (code[0]) {
            'P' -> when (code[2]) {
                '0', '1', '2' -> "Motor: mezcla de aire y combustible"
                '3' -> "Motor: encendido o fallos de combustión"
                '4' -> "Motor: control de emisiones"
                '5' -> "Motor: velocidad, ralentí o entradas auxiliares"
                '6' -> "Motor: centralita o sus circuitos"
                '7', '8', '9' -> "Transmisión"
                else -> "Motor"
            }
            'C' -> "Chasis (frenos, suspensión, dirección)"
            'B' -> "Carrocería (airbag, confort, iluminación)"
            'U' -> "Comunicación entre centralitas"
            else -> "Código desconocido"
        }
    }
}
