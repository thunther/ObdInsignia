package es.nando.obdinsignia

/**
 * Número de bastidor (VIN) leído del coche por OBD, decodificado dentro de la app.
 * El VIN completo no sale del teléfono: a las estadísticas solo van fabricante, código de modelo y año.
 *
 * Estructura (ISO 3779): 1-3 fabricante (WMI) · 4-8 modelo/carrocería/motor (VDS) · 9 control ·
 * 10 año del modelo · 11 planta · 12-17 número de serie (este no se envía nunca).
 */
object Vin {

    data class Info(
        val vin: String,
        val make: String,
        val country: String,
        val modelCode: String,     // caracteres 4-8
        val modelYear: Int?,       // carácter 10 (en coches europeos puede no venir)
        val plant: Char
    )

    /** Pide el VIN al coche: OBD estándar (09 02), UDS (22 F190) y GMLAN (1A 90), en ese orden. */
    fun read(conn: ObdConnection): String? {
        for (cmd in listOf("0902", "22F190", "1A90")) {
            val bytes = try {
                conn.query("7E0", cmd, 3000)
            } catch (e: Exception) {
                null
            } ?: continue
            val text = bytes.filter { it in 0x30..0x5A }.map { it.toChar() }.joinToString("")
            val vin = Regex("[A-HJ-NPR-Z0-9]{17}").findAll(text).lastOrNull()?.value
            if (vin != null) return vin
        }
        return null
    }

    fun decode(vin: String): Info {
        val wmi = vin.take(3)
        val (make, country) = WMI[wmi] ?: WMI2[wmi.take(2)] ?: ("Desconocido" to (COUNTRY[vin.take(1)] ?: "?"))
        return Info(
            vin = vin,
            make = make,
            country = country,
            modelCode = vin.substring(3, 8),
            modelYear = modelYear(vin[9]),
            plant = vin[10]
        )
    }

    /** Carácter 10: A=2010 … Y=2030, 1=2031 … 9=2039 (y el ciclo anterior, 1980-2009). */
    private fun modelYear(c: Char): Int? {
        val codes = "ABCDEFGHJKLMNPRSTVWXY123456789"
        val i = codes.indexOf(c)
        if (i < 0) return null
        val recent = 2010 + i
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        return if (recent <= year + 1) recent else recent - 30
    }

    private val COUNTRY = mapOf(
        "W" to "Alemania", "V" to "Francia/España", "Z" to "Italia", "S" to "Reino Unido", "T" to "Chequia/Suiza",
        "Y" to "Suecia/Finlandia", "U" to "Rumanía/Eslovaquia", "J" to "Japón", "K" to "Corea", "L" to "China",
        "1" to "EE. UU.", "4" to "EE. UU.", "5" to "EE. UU.", "2" to "Canadá", "3" to "México", "9" to "Brasil"
    )

    private val WMI = mapOf(
        "W0L" to ("Opel" to "Alemania"), "W0V" to ("Opel" to "Alemania"), "W0S" to ("Opel" to "Alemania"),
        "VSX" to ("Opel" to "España"), "SCC" to ("Lotus" to "Reino Unido"),
        "LGX" to ("BYD" to "China"), "LC0" to ("BYD" to "China"),
        "WVW" to ("Volkswagen" to "Alemania"), "WV1" to ("Volkswagen Comerciales" to "Alemania"),
        "WV2" to ("Volkswagen Comerciales" to "Alemania"), "WAU" to ("Audi" to "Alemania"), "WUA" to ("Audi" to "Alemania"),
        "WBA" to ("BMW" to "Alemania"), "WBS" to ("BMW M" to "Alemania"), "WMW" to ("Mini" to "Reino Unido"),
        "WDD" to ("Mercedes-Benz" to "Alemania"), "WDB" to ("Mercedes-Benz" to "Alemania"), "WDC" to ("Mercedes-Benz" to "Alemania"),
        "W1K" to ("Mercedes-Benz" to "Alemania"), "W1N" to ("Mercedes-Benz" to "Alemania"), "WP0" to ("Porsche" to "Alemania"),
        "WF0" to ("Ford" to "Alemania"), "WME" to ("Smart" to "Alemania"),
        "VSS" to ("SEAT" to "España"), "VS6" to ("Ford" to "España"), "VSK" to ("Nissan" to "España"), "VS7" to ("Citroën" to "España"),
        "VF1" to ("Renault" to "Francia"), "VF3" to ("Peugeot" to "Francia"), "VF7" to ("Citroën" to "Francia"),
        "VR3" to ("Peugeot" to "Francia"), "VR7" to ("Citroën" to "Francia"), "VR1" to ("DS" to "Francia"),
        "VNK" to ("Toyota" to "Francia"), "UU1" to ("Dacia" to "Rumanía"), "TMB" to ("Škoda" to "Chequia"),
        "TMA" to ("Hyundai" to "Chequia"), "U5Y" to ("Kia" to "Eslovaquia"), "ZFA" to ("Fiat" to "Italia"),
        "ZAR" to ("Alfa Romeo" to "Italia"), "ZLA" to ("Lancia" to "Italia"), "ZFF" to ("Ferrari" to "Italia"),
        "SAL" to ("Land Rover" to "Reino Unido"), "SAJ" to ("Jaguar" to "Reino Unido"), "SB1" to ("Toyota" to "Reino Unido"),
        "SJN" to ("Nissan" to "Reino Unido"), "SHH" to ("Honda" to "Reino Unido"), "YV1" to ("Volvo" to "Suecia"),
        "YS3" to ("Saab" to "Suecia"), "JMZ" to ("Mazda" to "Japón"), "JHM" to ("Honda" to "Japón"),
        "JMB" to ("Mitsubishi" to "Japón"), "JN1" to ("Nissan" to "Japón"), "JS2" to ("Suzuki" to "Japón"),
        "TSM" to ("Suzuki" to "Hungría"), "JTD" to ("Toyota" to "Japón"), "JTE" to ("Toyota" to "Japón"),
        "KNA" to ("Kia" to "Corea"), "KNE" to ("Kia" to "Corea"), "KMH" to ("Hyundai" to "Corea"),
        "NMT" to ("Toyota" to "Turquía"), "NM0" to ("Ford" to "Turquía"), "LRW" to ("Tesla" to "China"),
        "5YJ" to ("Tesla" to "EE. UU."), "XW8" to ("Volkswagen" to "Rusia")
    )

    private val WMI2 = mapOf(
        "JT" to ("Toyota" to "Japón"), "W0" to ("Opel" to "Alemania"), "1G" to ("General Motors" to "EE. UU."),
        "1F" to ("Ford" to "EE. UU."), "KL" to ("Chevrolet/Daewoo" to "Corea")
    )
}
