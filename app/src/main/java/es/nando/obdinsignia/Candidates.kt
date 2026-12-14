package es.nando.obdinsignia

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * PIDs "candidatos": datos encontrados con el escáner que aún no sabemos qué son.
 * Se ven en su propia sección (con contraseña) para ir identificándolos y ponerles nombre.
 */
object CandidateStore {

    private const val PREFS = "obd"
    private const val KEY = "candidates"
    private const val KEY_SEEDED = "candidates_seed_v1"
    private const val KEY_CLUTCH_MOVED = "candidates_clutch_moved"

    /** Bits que cambiaron al arrancar en el escaneo del Insignia 2.0 CDTI (posible manocontacto de aceite). */
    private val SEED = listOf(
        "2020" to 7, "1127" to 4, "203F" to 0,
        "206A" to 7, "1123" to 4, "1131" to 2, "3263" to 4
    ).map { (did, bit) -> CustomPid("Candidato", "7E0", "22$did", "{A:$bit}", "") }

    fun load(ctx: Context): List<CustomPid> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = read(ctx)
        if (!prefs.getBoolean(KEY_SEEDED, false)) {
            val merged = saved + SEED.filter { s -> saved.none { it.command == s.command && it.formula == s.formula } }
            save(ctx, merged)
            prefs.edit().putBoolean(KEY_SEEDED, true).apply()
            return load(ctx)
        }
        // El 221125 bit 2 resultó ser el embrague: ya es un PID normal (pantalla «Otros»)
        if (!prefs.getBoolean(KEY_CLUTCH_MOVED, false)) {
            val rest = saved.filterNot { it.command == "221125" && it.formula == "{A:2}" }
            save(ctx, rest)
            prefs.edit().putBoolean(KEY_CLUTCH_MOVED, true).apply()
            return rest
        }
        return saved
    }

    private fun read(ctx: Context): List<CustomPid> {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                CustomPid(o.getString("name"), o.getString("header"), o.getString("command"), o.getString("formula"), o.optString("unit"))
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

    /** Clave de la casilla: un mismo DID puede tener varios bits candidatos. */
    fun key(c: CustomPid) = "cand:" + c.header + c.command + c.formula

    /** Si la fórmula es un bit "{A:7}", devuelve (byte, bit). */
    fun bitOf(c: CustomPid): Pair<Int, Int>? {
        val m = Regex("""^\{([A-H]):(\d)\}$""").find(c.formula.trim().uppercase()) ?: return null
        return (m.groupValues[1][0] - 'A') to m.groupValues[2].toInt()
    }
}
