package es.nando.obdinsignia

/**
 * Importa y exporta PIDs personalizados en el formato CSV de Torque:
 *   Nombre,NombreCorto,ModoYPID,Ecuación,Mín,Máx,Unidades,Cabecera
 * Ejemplo: Temp. cambio,TFT,221E1C,((A*256)+B)/16,-40,150,°C,7E1
 */
object PidImport {

    data class Result(val pids: List<CustomPid>, val skipped: List<String>)

    fun parse(text: String): Result {
        val pids = mutableListOf<CustomPid>()
        val skipped = mutableListOf<String>()
        for (rawLine in text.lines()) {
            val line = rawLine.trim().removePrefix("﻿")
            if (line.isEmpty() || line.startsWith("#")) continue
            val f = splitCsv(line)
            if (f.size < 4) {
                skipped.add("$line → faltan columnas")
                continue
            }
            // Fila de títulos
            if (f[0].equals("Name", true) || f[2].equals("ModeAndPID", true) || f[2].contains("PID", true)) continue

            val name = f[0].ifBlank { f[1] }.take(30)
            val command = f[2].replace(" ", "").uppercase().removePrefix("0X")
            val formula = f[3].trim().uppercase()
            val unit = f.getOrNull(6)?.trim().orEmpty()
            val header = f.getOrNull(7)?.replace(" ", "")?.uppercase()?.removePrefix("0X")
                ?.takeIf { it.isNotBlank() }
                ?: if (command.startsWith("01")) "7DF" else "7E0"

            val pid = CustomPid(name, header, command, formula, unit)
            val error = pid.validate()
            if (error != null) skipped.add("$name → $error") else pids.add(pid)
        }
        return Result(pids, skipped)
    }

    /** Exporta en el mismo formato, para copia de seguridad o para usar en Torque. */
    fun toCsv(list: List<CustomPid>): String {
        val sb = StringBuilder("Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header\n")
        for (p in list) {
            sb.append(listOf(p.name, p.name.take(8), p.command, p.formula, "", "", p.unit, p.header)
                .joinToString(",") { quote(it) }).append('\n')
        }
        return sb.toString()
    }

    private fun quote(s: String) =
        if (s.contains(',') || s.contains('"')) "\"" + s.replace("\"", "\"\"") + "\"" else s

    /** Separa una línea CSV respetando las comillas. */
    private fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> inQuotes = !inQuotes
                c == ',' && !inQuotes -> { out.add(cur.toString().trim()); cur.setLength(0) }
                else -> cur.append(c)
            }
            i++
        }
        out.add(cur.toString().trim())
        return out
    }
}
