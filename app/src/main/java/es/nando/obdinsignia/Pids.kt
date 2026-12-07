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
    val calc: (IntArray) -> Double?
)

object StandardPids {
    val ALL = listOf(
        StandardPid("coolant", "Refrigerante", "°C", "0105", 0) { b -> b.getOrNull(0)?.let { it - 40.0 } },
        StandardPid("rpm", "RPM", "rpm", "010C", 0) { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 4.0 else null },
        StandardPid("load", "Carga motor", "%", "0104", 0) { b -> b.getOrNull(0)?.let { it * 100.0 / 255.0 } },
        StandardPid("intake", "Aire admisión", "°C", "010F", 0) { b -> b.getOrNull(0)?.let { it - 40.0 } }
    )
}

/** PID personalizado (normalmente modo 22, propio de Opel/GM). */
data class CustomPid(
    val name: String,
    val header: String,
    val command: String,
    val formula: String,
    val unit: String
) {
    val key: String get() = "c:$header:$command:$name"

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
    private const val KEY_DEFAULTS = "defaults_v1"

    /**
     * PIDs de modo 22 para el FAP que usa la comunidad de Insignia (Torque Pro) en los 2.0 CDTI.
     * No son oficiales: si algún valor no cuadra, se edita o se borra desde la app.
     */
    private val DEFAULTS = listOf(
        CustomPid("Saturación FAP", "7E0", "22336A", "A", "%"),
        CustomPid("Km desde regeneración", "7E0", "223039", "A*256+B", "km"),
        CustomPid("Fase regeneración", "7E0", "2220F2", "A", "")
    )

    fun load(ctx: Context): List<CustomPid> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = readSaved(ctx)
        if (prefs.getBoolean(KEY_DEFAULTS, false)) return saved

        // Primera vez: añadimos los PIDs del FAP que no estén ya
        val merged = saved + DEFAULTS.filter { d -> saved.none { it.command == d.command } }
        save(ctx, merged)
        prefs.edit().putBoolean(KEY_DEFAULTS, true).apply()
        return merged
    }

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
        for (p in list) {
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
