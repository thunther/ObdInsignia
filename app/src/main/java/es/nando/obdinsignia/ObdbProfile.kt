package es.nando.obdinsignia

import android.content.Context
import org.json.JSONObject

/**
 * Perfiles de datos por marca sacados de OBDb (https://github.com/OBDb, licencia CC BY-SA 4.0).
 * Los genera tools/obdb_import.py en assets/obdb/<grupo>.json; hay un grupo por familia de marcas que
 * comparten centralitas (VAG, Stellantis, Renault-Dacia, Toyota, Hyundai-Kia…).
 *
 * Cada coche tiene unos pocos de todos estos datos, así que la app los prueba poco a poco la primera vez
 * ([ObdbDiscovery]) y solo muestra los que contestan, en la pestaña de la marca.
 */
object ObdbProfile {

    /** Marca de los datos en [CustomPid.source] */
    const val SOURCE = "obdb"

    class Profile(
        val group: String,
        val makes: List<String>,
        val pids: List<CustomPid>,
        /** Peticiones distintas (cabecera + comando) en el orden de búsqueda: primero las del modelo */
        val commands: List<Pair<String, String>>,
        /** Cuántas de [commands] son del modelo del bastidor (0 = no se conoce el modelo) */
        val modelCount: Int,
        val modelCode: String?
    ) {
        val title: String get() = makes.firstOrNull() ?: group
    }

    @Volatile private var wmiIndex: Map<String, String>? = null
    @Volatile private var cached: Profile? = null

    /** Grupo de OBDb para el bastidor, o null si no hay perfil de esa marca. */
    fun groupFor(ctx: Context, vin: String?): String? {
        if (vin.isNullOrEmpty() || vin.length < 3) return null
        return index(ctx)[vin.take(3).uppercase()]
    }

    private fun index(ctx: Context): Map<String, String> {
        wmiIndex?.let { return it }
        val map = HashMap<String, String>()
        try {
            val json = JSONObject(ctx.assets.open("obdb/index.json").bufferedReader(Charsets.UTF_8).readText())
            for (group in json.keys()) {
                val wmi = json.getJSONObject(group).getJSONArray("wmi")
                for (i in 0 until wmi.length()) map[wmi.getString(i)] = group
            }
        } catch (e: Exception) {
        }
        wmiIndex = map
        return map
    }

    /** Carga el perfil del grupo, quitando lo que no es de ese año de modelo (si se sabe). */
    fun load(ctx: Context, group: String, vin: String?): Profile? {
        val modelYear = vin?.let { Vin.decode(it).modelYear }
        val code = vin?.takeIf { it.length >= 8 }?.substring(6, 8)?.uppercase()
        cached?.let { if (it.group == group && it.modelCode == code) return it }
        return try {
            val json = JSONObject(ctx.assets.open("obdb/$group.json").bufferedReader(Charsets.UTF_8).readText())
            val makes = json.getJSONArray("makes").let { a -> (0 until a.length()).map { a.getString(it) } }
            val pids = ArrayList<CustomPid>()
            val cmds = json.getJSONArray("commands")
            val order = ArrayList<Pair<String, String>>()
            val byIndex = HashMap<Int, Pair<String, String>>()
            for (i in 0 until cmds.length()) {
                val c = cmds.getJSONObject(i)
                if (!yearMatches(c.optJSONArray("y"), modelYear)) continue
                val header = c.getString("h")
                val command = c.getString("c")
                order += header to command
                byIndex[i] = header to command
                val sigs = c.getJSONArray("s")
                for (j in 0 until sigs.length()) {
                    val s = sigs.getJSONObject(j)
                    pids += CustomPid(s.getString("n"), header, command, s.getString("f"), s.optString("u"), SOURCE)
                }
            }
            // Lo del modelo del bastidor va primero (sale en menos de un minuto); luego el resto de la marca
            val model = code?.let { json.optJSONObject("models")?.optJSONArray(it) }
                ?.let { a -> (0 until a.length()).mapNotNull { byIndex[a.getInt(it)] } }.orEmpty()
            val commands = (model + order).distinct()
            Profile(group, makes, pids, commands, model.size, code).also { cached = it }
        } catch (e: Exception) {
            null
        }
    }

    /** [desde, hasta, años sueltos] de OBDb; sin año de modelo se acepta todo. */
    private fun yearMatches(y: org.json.JSONArray?, year: Int?): Boolean {
        if (y == null || year == null) return true
        val from = if (y.isNull(0)) null else y.getInt(0)
        val to = if (y.isNull(1)) null else y.getInt(1)
        val years = if (y.isNull(2)) null else y.getJSONArray(2).let { a -> (0 until a.length()).map { a.getInt(it) } }
        if (from != null && to != null) {
            if (from <= to && year in from..to) return true
            if (from > to && (year >= from || year <= to)) return true
        } else if (from != null && year >= from) return true
        else if (to != null && year <= to) return true
        if (years != null && year in years) return true
        return from == null && to == null && years == null
    }
}

/**
 * Qué datos del perfil de OBDb contesta este coche. Se prueba de poco en poco mientras la app lee
 * (unas pocas peticiones por vuelta) y se guarda por coche, así solo se hace una vez.
 *  - NO DATA / sin respuesta en las 3 primeras peticiones a una centralita → no está: se salta entera
 *  - 7F (la centralita dice que no tiene ese dato) → se descarta ese dato
 *  - respuesta buena → el dato sale en la pestaña de la marca
 */
class ObdbDiscovery(ctx: Context, private val carKey: String, private val profile: ObdbProfile.Profile) {

    private val prefs = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE)
    private val pfx = "obdb_${profile.group}_$carKey"

    /** «cabecera:comando» que contestan */
    val answered: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply {
        addAll(prefs.getStringSet("${pfx}_ok", emptySet()).orEmpty())
    }
    private val deadHeaders: MutableSet<String> = HashSet(prefs.getStringSet("${pfx}_dead", emptySet()).orEmpty())
    private val liveHeaders: MutableSet<String> = HashSet(prefs.getStringSet("${pfx}_live", emptySet()).orEmpty())
    private var next = prefs.getInt("${pfx}_next", 0)
    /** Peticiones seguidas sin respuesta por cabecera (3 = esa centralita no está) */
    private val silent = HashMap<String, Int>()

    val done: Boolean get() = next >= profile.commands.size
    val progress: Int get() = if (profile.commands.isEmpty()) 100 else next * 100 / profile.commands.size

    fun isAnswered(c: CustomPid) = "${c.header}:${c.command}" in answered

    /**
     * Prueba hasta [max] peticiones. Devuelve true si ha encontrado datos nuevos (para rehacer la pestaña).
     */
    fun step(conn: ObdConnection, max: Int): Boolean {
        var found = false
        var n = 0
        while (n < max && next < profile.commands.size) {
            val (h, c) = profile.commands[next++]
            if (h in deadHeaders) continue
            n++
            val raw = conn.queryText(h, c, 600).uppercase()
            val bytes = ObdParser.dataBytes(raw, c)
            when {
                bytes != null -> {
                    liveHeaders += h
                    silent.remove(h)
                    if (answered.add("$h:$c")) found = true
                }
                raw.contains("7F") -> {
                    liveHeaders += h
                    silent.remove(h)
                }
                // Nadie contesta en esa cabecera: si nunca ha contestado, tras 3 intentos la centralita no está
                h !in liveHeaders -> {
                    val k = (silent[h] ?: 0) + 1
                    silent[h] = k
                    if (k >= 3) deadHeaders += h
                }
            }
        }
        save()
        return found
    }

    private fun save() {
        prefs.edit()
            .putStringSet("${pfx}_ok", HashSet(answered))
            .putStringSet("${pfx}_dead", HashSet(deadHeaders))
            .putStringSet("${pfx}_live", HashSet(liveHeaders))
            .putInt("${pfx}_next", next)
            .apply()
    }
}
