package es.nando.obdinsignia

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** PID estándar OBD2 (modo 01). */
class StandardPid(
    val key: String,
    val label: String,
    val unit: String,
    val command: String,
    val decimals: Int,
    /** true = pantalla principal; false = pantalla «Otros» */
    val primary: Boolean,
    val calc: (IntArray) -> Double?
)

object StandardPids {
    val ALL = listOf(
        StandardPid("coolant", "Refrigerante", "°C", "0105", 0, true) { b -> b.getOrNull(0)?.let { it - 40.0 } },
        StandardPid("rpm", "RPM", "rpm", "010C", 0, false) { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 4.0 else null },
        StandardPid("load", "Carga motor", "%", "0104", 0, false) { b -> b.getOrNull(0)?.let { it * 100.0 / 255.0 } },
        // Temperaturas: el byte a 0 (−40 °C) es lo que mandan las centralitas cuando no tienen ese sensor
        StandardPid("intake", "Aire admisión", "°C", "010F", 0, false) { b -> b.getOrNull(0)?.takeIf { it > 0 }?.let { it - 40.0 } },
        // La caja CANbus de la pantalla no manda la velocidad: se lee del motor por OBD
        StandardPid("speed", "Velocidad", "km/h", "010D", 0, false) { b -> b.getOrNull(0)?.toDouble() },
        // Comprobados en el Insignia con un registro Bluetooth de otra app (20/12/2026)
        StandardPid("fuel", "Nivel combustible", "%", "012F", 0, false) { b -> b.getOrNull(0)?.let { it * 100.0 / 255.0 } },
        StandardPid("maf", "Caudal de aire (MAF)", "g/s", "0110", 1, false) { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 100.0 else null },
        StandardPid("map", "Presión colector", "kPa", "010B", 0, false) { b -> b.getOrNull(0)?.toDouble() },
        StandardPid("baro", "Presión atmosférica", "kPa", "0133", 0, false) { b -> b.getOrNull(0)?.toDouble() },
        StandardPid("ambient", "Temp. ambiente (motor)", "°C", "0146", 0, false) { b -> b.getOrNull(0)?.takeIf { it > 0 }?.let { it - 40.0 } },
        StandardPid("throttle", "Acelerador", "%", "0111", 0, false) { b -> b.getOrNull(0)?.let { it * 100.0 / 255.0 } },
        StandardPid("throttle_rel", "Acelerador relativo", "%", "0145", 0, false) { b -> b.getOrNull(0)?.let { it * 100.0 / 255.0 } },
        StandardPid("egr_cmd", "EGR pedida", "%", "012C", 0, false) { b -> b.getOrNull(0)?.let { it * 100.0 / 255.0 } },
        StandardPid("egr_err", "Error EGR", "%", "012D", 0, false) { b -> b.getOrNull(0)?.let { (it - 128) * 100.0 / 128.0 } },
        // Vistos con Torque en el Insignia (21/12/2026), comprobados con sus capturas
        StandardPid("torque", "Par motor real", "%", "0162", 0, false) { b -> b.getOrNull(0)?.let { it - 125.0 } },
        StandardPid("torque_dem", "Par pedido", "%", "0161", 0, false) { b -> b.getOrNull(0)?.let { it - 125.0 } },
        StandardPid("torque_ref", "Par máximo del motor", "Nm", "0163", 0, false) { b -> if (b.size >= 2) b[0] * 256.0 + b[1] else null },
        StandardPid("cact", "Temp. intercooler", "°C", "0177", 0, false) { b -> b.getOrNull(1)?.takeIf { it > 0 }?.let { it - 40.0 } },
        StandardPid("run_time", "Tiempo desde arranque", "min", "011F", 0, false) { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 60.0 else null },
        StandardPid("dist_dtc", "Km desde borrado de códigos", "km", "0131", 0, false) { b -> if (b.size >= 2) b[0] * 256.0 + b[1] else null },
        StandardPid("ecu_volt", "Tensión centralita", "V", "0142", 2, false) { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 1000.0 else null },
        // Vistos con OpenOBD en el Insignia (21/12/2026): el primer byte dice qué sensores trae
        StandardPid("dpf_temp", "Temp. entrada FAP (en vivo)", "°C", "017C", 0, false) { b ->
            if (b.size >= 3 && (b[0] and 1) == 1) (b[1] * 256 + b[2]) / 10.0 - 40 else null
        },
        StandardPid("dpf_dp_std", "Presión dif. FAP (fina)", "kPa", "017A", 2, false) { b ->
            if (b.size >= 3 && (b[0] and 1) == 1) (b[1] * 256 + b[2]).let { if (it > 32767) it - 65536 else it } / 100.0 else null
        }
    )
}

/** PID personalizado (normalmente modo 22, propio de Opel/GM). */
data class CustomPid(
    val name: String,
    val header: String,
    val command: String,
    val formula: String,
    val unit: String,
    /** "" = de la app o del usuario; [ObdbProfile.SOURCE] = perfil de la marca (no se guarda) */
    val source: String = ""
) {
    val key: String get() = "c:$header:$command:$name"

    /** false = pantalla «Otros» (los del FAP y la batería tienen su propia pantalla) */
    val primary: Boolean get() = command !in SECONDARY_COMMANDS

    companion object {
        private val SECONDARY_COMMANDS = setOf(
            "223278", "223047",                       // km medios entre regen., regen. interrumpidas
            "223279", "22327A", "223276",             // datos medios de regeneración y km del FAP
            "2290F8", "2290FB", "2280B6",             // batería (módulo 241)
            "221125",                                 // embrague
            "22508D", "22119F",                       // segundas lecturas GM (hollín, vida del aceite)
            "2218E7", "2220E3", "22328A", "2236A7"    // nº regeneraciones, turbo real/pedido, filtro de aire
        )
    }

    fun validate(): String? {
        if (name.isEmpty()) return "Pon un nombre"
        if (!header.matches(Regex("[0-9A-F]{3}|[0-9A-F]{6}"))) return "Cabecera no válida (3 o 6 caracteres hex, ej. 7E0)"
        if (command.length < 4 || !command.matches(Regex("([0-9A-F]{2})+"))) return "Comando no válido (hex, ej. 22XXXX)"
        return try {
            Formula(formula).eval(IntArray(8) { 1 })
            null
        } catch (e: IllegalArgumentException) {
            "Fórmula no válida: ${e.message}"
        }
    }
}

object CustomPidStore {
    private const val PREFS = "obd"
    private const val KEY = "custom_pids"
    private const val KEY_DEFAULTS = "defaults_v11"

    /** PIDs de la primera versión, que no responden en el Insignia: se retiran al actualizar. */
    private val WHEEL_COMMANDS = setOf("224051", "224052", "224053", "224054")

    private val OLD_DEFAULT_COMMANDS = setOf("22336A", "223039", "2220F2", "22005C")

    /**
     * PIDs de modo 22 del FAP para el Insignia 2.0 CDTI.
     * No son oficiales: si algún valor no cuadra, se edita o se borra desde la app.
     */
    private val DEFAULTS = listOf(
        CustomPid("Saturación FAP", "7E0", "223275", "A", "%"),
        CustomPid("Progreso regeneración", "7E0", "223274", "A*100/255", "%"),   // 0 = sin regenerar; sube hasta 100 % (OPL Monitor, 22/12/2026)
        CustomPid("Km desde regeneración", "7E0", "223277", "A*65536+B*256+C", "km"),
        CustomPid("Km medios entre regen.", "7E0", "223278", "A*65536+B*256+C", "km"),
        CustomPid("Regen. interrumpidas", "7E0", "223047", "A*256+B", ""),
        // Comprobados con un registro Bluetooth de otra app en el Insignia del autor (14/12/2026)
        CustomPid("Temp. escape (EGT)", "7E0", "22303A", "(A*256+B)/10-40", "°C"),
        CustomPid("Presión diferencial FAP", "7E0", "223273", "A", "kPa"),
        CustomPid("Temp. aceite", "7E0", "221154", "A-40", "°C"),
        CustomPid("Temp. media FAP en regen.", "7E0", "223279", "A*5-40", "°C"),
        CustomPid("Duración media regen.", "7E0", "22327A", "A*256+B", "s"),
        CustomPid("Km desde cambio de FAP", "7E0", "223276", "A*65536+B*256+C", "km"),
        CustomPid("Carga batería (SOC)", "241", "2290F8", "(A*256+B)*100/32768", "%"),
        CustomPid("Corriente batería", "241", "2290FB", "(A*256+B-{A:7}*65536)/128", "A"),
        CustomPid("Alternador (PWM)", "241", "2280B6", "A*100/255", "%"),
        // Identificado por el autor entre los candidatos del escáner
        CustomPid("Embrague pisado", "7E0", "221125", "{A:2}", ""),

        // Módulo de frenos (EBCM, cabecera 243): pantalla «Frenos»
        CustomPid("Pedal de freno pisado", "243", "224075", "{A:7}", ""),
        CustomPid("Presión de freno (sensor)", "243", "224070", "A*5/255", "V"),
        CustomPid("Ángulo de volante", "243", "224031", "(A*256+B-{A:7}*65536)*0.022", "°"),
        CustomPid("Rueda del. izq.", "243", "224051", "A/1.5", "km/h"),
        CustomPid("Rueda del. der.", "243", "224052", "A/1.5", "km/h"),
        CustomPid("Rueda tras. izq.", "243", "224053", "A/1.5", "km/h"),
        CustomPid("Rueda tras. der.", "243", "224054", "A/1.5", "km/h"),
        CustomPid("Tensión módulo ABS", "243", "22402D", "A/15", "V"),
        CustomPid("Tensión bomba ABS", "243", "224071", "A/15", "V"),

        // PIDs de la centralita GM/Opel. Datos de OBDb (https://github.com/OBDb, CC BY-SA 4.0),
        // tal como los usa OpenOBD (https://github.com/Garcy99/OpenOBD, licencia MIT).
        CustomPid("Presión aceite", "7E0", "222345", "A*0.04", "bar"),
        CustomPid("Vida del aceite", "7E0", "224DC0", "A*100/255", "%"),
        CustomPid("Hollín FAP (GM)", "7E0", "2218E4", "(A*256+B)*763/50000", "%"),
        CustomPid("Temp. FAP (GM)", "7E0", "2218DE", "(A*256+B)*0.019608-40", "°C"),
        CustomPid("Km desde regen. (GM)", "7E0", "223807", "(A*65536+B*256+C)/10", "km"),
        CustomPid("Regeneraciones (GM)", "7E0", "2218E7", "A*256+B", ""),
        CustomPid("Hollín FAP 2 (GM)", "7E0", "22508D", "(A*256+B)/650", "%"),
        CustomPid("Vida del aceite 2", "7E0", "22119F", "A", "%"),
        CustomPid("Turbo real (GM)", "7E0", "2220E3", "(A*256+B)/100", "kPa"),
        CustomPid("Turbo pedido (GM)", "7E0", "22328A", "(A*256+B)/100", "kPa"),
        CustomPid("Vida filtro aire", "7E0", "2236A7", "A", "%"),

        // Vistos en un registro Bluetooth de OBD Arturo en el Insignia (20/12/2026)
        CustomPid("Presión rail gasóleo", "7E0", "220023", "(A*256+B)/10", "bar"),   // 10 bar parado, ~300-370 al ralentí
        CustomPid("Sensor presión dif. FAP", "7E0", "223035", "A*5/255", "V"),       // 0,39 V al ralentí
        CustomPid("EGR (GM)", "7E0", "221152", "A*100/255", "%"),                   // confirmado con OPL Monitor (0-3 % al ralentí)

        // Vistos en un registro Bluetooth de OPL Monitor en el Insignia (21/12/2026), comprobados con sus capturas
        CustomPid("Temp. combustible", "7E0", "223218", "A-40", "°C"),
        CustomPid("Presión rail pedida", "7E0", "22308A", "(A*256+B)/10", "bar"),
        CustomPid("Corrección inyector 1", "7E0", "2232B2", "SIGNED(A)/10", "mm³"),
        CustomPid("Corrección inyector 2", "7E0", "2232B3", "SIGNED(A)/10", "mm³"),
        CustomPid("Corrección inyector 3", "7E0", "2232B4", "SIGNED(A)/10", "mm³"),
        CustomPid("Corrección inyector 4", "7E0", "2232B5", "SIGNED(A)/10", "mm³"),
        CustomPid("Temp. admisión 2", "7E0", "222006", "A-40", "°C"),
        CustomPid("Tensión sensor refrigerante", "7E0", "223209", "A*5/255", "V"),
        CustomPid("Aire acondicionado", "7E0", "221123", "{A:4}", ""),
        CustomPid("Electroventilador", "7E0", "221122", "{A:7}", ""),
        CustomPid("Presión A/C", "7E0", "221564", "A*14", "kPa"),
        CustomPid("Tensión sensor presión A/C", "7E0", "221144", "A*5/255", "V")
    )

    /**
     * Batería de alta tensión de los eléctricos e híbridos enchufables BYD (BMS, cabecera 7E7 → 7EF; valores
     * con el byte bajo primero). Comprobados con Car Scanner en un BYD Atto 3 (registro Bluetooth, 01/01/2027).
     * Solo se muestran en la pestaña «Batería EV», que sale solo si el coche es eléctrico.
     */
    val EV_BYD = listOf(
        CustomPid("Carga batería HV", "7E7", "220005", "A", "%"),
        CustomPid("Tensión batería HV", "7E7", "220008", "B*256+A", "V"),
        CustomPid("Corriente batería HV", "7E7", "220009", "(B*256+A-5000)/10", "A"),
        CustomPid("Temp. media batería HV", "7E7", "220032", "A-40", "°C"),
        CustomPid("Temp. celda más fría", "7E7", "22002F", "A-40", "°C"),
        CustomPid("Temp. celda más caliente", "7E7", "220031", "A-40", "°C"),
        CustomPid("Tensión celda más baja", "7E7", "22002B", "(B*256+A)/1000", "V"),
        CustomPid("Tensión celda más alta", "7E7", "22002D", "(B*256+A)/1000", "V"),
        CustomPid("Capacidad actual batería", "7E7", "221FFC", "(D*256+C)/100", "Ah"),
        CustomPid("Capacidad de fábrica", "7E7", "221FFE", "(D*256+C)/100", "Ah"),
        CustomPid("Potencia máx. de carga", "7E7", "22000A", "(B*256+A)/10", "kW"),
        CustomPid("Potencia máx. de descarga", "7E7", "22000E", "(B*256+A)/10", "kW"),
        CustomPid("Ciclos de carga", "7E7", "22000B", "B*256+A", ""),
        CustomPid("Energía cargada total", "7E7", "220011", "B*256+A", "kWh"),
        CustomPid("Energía gastada total", "7E7", "220012", "B*256+A", "kWh"),
        // Centralita de potencia (PDC, 7E2 → 7EA)
        CustomPid("Temp. refrigerante EV", "7E2", "220019", "A-40", "°C"),
        CustomPid("Tensión batería 12 V", "7E2", "22021B", "(B*256+A)/10", "V")
    )

    /** Dato de la batería de un eléctrico (pestaña «Batería EV»). */
    fun isEv(c: CustomPid) = EV_BYD.any { it.header.equals(c.header, true) && it.command.equals(c.command, true) }

    /** PID que la app ya conoce con esa cabecera y comando (para nombrar solos los que encuentra el escáner). */
    fun known(header: String, command: String): CustomPid? =
        DEFAULTS.firstOrNull { it.header.equals(header, true) && it.command.equals(command, true) }

    fun load(ctx: Context): List<CustomPid> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = readSaved(ctx)

        // Las correcciones de fórmulas se aplican siempre (no dependen de la versión de los PIDs de fábrica)
        val fixed = applyFixes(saved)
        if (prefs.getBoolean(KEY_DEFAULTS, false)) {
            if (fixed != saved) save(ctx, fixed)
            return fixed
        }

        // Al actualizar: quitamos los PIDs antiguos y añadimos los nuevos que no estén ya
        val kept = fixed.filter { it.command !in OLD_DEFAULT_COMMANDS }
        val merged = kept + (DEFAULTS + EV_BYD).filter { d ->
            kept.none { it.command.equals(d.command, true) && it.header.equals(d.header, true) }
        }
        save(ctx, merged)
        prefs.edit().putBoolean(KEY_DEFAULTS, true).apply()
        return merged
    }

    private fun applyFixes(list: List<CustomPid>): List<CustomPid> = list
        // 223279 no es la temperatura en directo del FAP sino la media durante las regeneraciones
        .map { if (it.command == "223279" && it.formula != "A*5-40") it.copy(name = "Temp. media FAP en regen.", formula = "A*5-40") else it }
        // El PWM del alternador es de 1 byte (con 2 bytes daba ERR)
        .map { if (it.command == "2280B6" && it.formula == "(A*256+B)*100/65535") it.copy(formula = "A*100/255") else it }
        // La velocidad de las ruedas va en pasos de 1/1,5 km/h (a 100 km/h el módulo da 150)
        .map { if (it.command in WHEEL_COMMANDS && it.formula == "A") it.copy(formula = "A/1.5") else it }
        // En el Insignia la temperatura de aceite GM viene directa en °C (con A-40 daba -20 °C en frío)
        .map { if (it.command == "22005C" && it.formula == "A-40") it.copy(formula = "A") else it }

    private fun readSaved(ctx: Context): List<CustomPid> {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                CustomPid(
                    o.getString("name"),
                    o.getString("header"),
                    o.getString("command"),
                    o.getString("formula"),
                    o.optString("unit")
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    fun save(ctx: Context, list: List<CustomPid>) {
        val arr = JSONArray()
        for (p in list.filter { it.source.isEmpty() }) {
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("header", p.header)
                    .put("command", p.command)
                    .put("formula", p.formula)
                    .put("unit", p.unit)
            )
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
