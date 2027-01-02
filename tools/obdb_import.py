#!/usr/bin/env python3
"""
Convierte los perfiles de OBDb (https://github.com/OBDb, licencia CC BY-SA 4.0) al formato de la app.

Uso:  python3 tools/obdb_import.py --download /tmp/obdb      (baja los repos de marca de OBDb)
      python3 tools/obdb_import.py /tmp/obdb app/src/main/assets/obdb

Cada repo de marca de OBDb (p. ej. «Volkswagen-main») trae signalsets/v3/default.json. Se agrupan las
marcas que comparten centralitas (grupo VAG, Stellantis, Renault-Dacia, Hyundai-Kia…) y se guarda un JSON
por grupo con solo lo que la app sabe pedir hoy:
  - CAN de 11 bits (cabecera de 3 cifras), servicios 22 y 21
  - sin direccionamiento extendido, sin sesión de diagnóstico especial y con la respuesta en cabecera+8
Cada dato se convierte en una fórmula de la app: RAW(bit, largo) o RAWL (bytes al revés), SRAW/SRAWL con signo.

Los datos resultantes siguen bajo CC BY-SA 4.0 (ver THIRD_PARTY_NOTICES.md).
"""
import json, os, sys, hashlib

# Marcas de OBDb por grupo, y los fabricantes de bastidor (WMI) de cada grupo
GROUPS = {
    "vag":        (["Volkswagen", "SEAT", "Seat", "Cupra", "Skoda", "Audi"],
                   ["WVW", "WV1", "WV2", "WVG", "VSS", "TMB", "WAU", "WUA", "TRU"]),
    "stellantis": (["Peugeot", "Citroen", "Fiat", "VauxhallOpel"],
                   ["VF3", "VR3", "VF7", "VR7", "ZFA", "ZFC", "W0V"]),
    "renault":    (["Renault", "Dacia"], ["VF1", "VF6", "UU1", "VGA"]),
    "toyota":     (["Toyota"], ["JTD", "JTE", "JTH", "JTM", "JTN", "JTK", "JTJ", "SB1", "VNK", "NMT"]),
    "hyundai_kia": (["Hyundai", "Kia"], ["KMH", "KMF", "TMA", "NLH", "KNA", "KNE", "KND", "U5Y", "U6Y"]),
    "ford":       (["Ford"], ["WF0", "1FA", "1FM", "1FT", "3FA", "NM0"]),
    "nissan":     (["Nissan"], ["SJN", "VSK", "JN1", "JN8", "VWA"]),
    "byd":        (["BYD"], ["LGX", "LC0"]),
    "mg":         (["MG"], ["LSJ", "SDP"]),
    "bmw":        (["BMW"], ["WBA", "WBS", "WBY", "WMW"]),
    "mercedes":   (["Mercedes-Benz"], ["WDD", "WDB", "W1K", "W1N", "WDC"]),
    "volvo":      (["Volvo"], ["YV1", "YV4", "LVY"]),
    "mazda":      (["Mazda"], ["JMZ", "JM1"]),
    "honda":      (["Honda"], ["SHH", "SHS", "JHM"]),
}

UNITS = {
    "celsius": "°C", "volts": "V", "amps": "A", "percent": "%", "kilometersPerHour": "km/h",
    "kilometers": "km", "meters": "m", "rpm": "rpm", "kilopascal": "kPa", "bar": "bar", "degrees": "°",
    "kilowatts": "kW", "watts": "W", "kilowattHours": "kWh", "wattHours": "Wh", "ampereHours": "Ah",
    "newtonMeters": "Nm", "liters": "l", "milliliters": "ml", "seconds": "s", "minutes": "min",
    "hours": "h", "days": "días", "milligrams": "mg", "grams": "g", "gramsPerSecond": "g/s",
    "millivolts": "mV", "milliamps": "mA", "ohms": "Ω", "kilogramsPerHour": "kg/h",
    "litersPerHour": "l/h", "hertz": "Hz", "pascal": "Pa", "hectopascal": "hPa",
    "metersPerSecondSquared": "m/s²", "degreesPerSecond": "°/s", "months": "meses",
    "scalar": "", "normal": "", "coulombs": "C", "kiloohms": "kΩ", "milliseconds": "ms",
}


# Nombres más frecuentes en español (el resto se queda en inglés, como viene en OBDb)
NAMES_ES = {
    "Odometer": "Kilómetros totales", "Engine oil temperature": "Temp. aceite motor", "Vehicle speed": "Velocidad",
    "Front left wheel speed": "Velocidad rueda del. izq.", "Front right wheel speed": "Velocidad rueda del. der.",
    "Rear left wheel speed": "Velocidad rueda tras. izq.", "Rear right wheel speed": "Velocidad rueda tras. der.",
    "Accelerator pedal position": "Pedal del acelerador", "Transmission fluid temperature": "Temp. aceite caja de cambios",
    "Transmission oil temperature": "Temp. aceite caja de cambios", "Automatic transmission fluid temperature": "Temp. aceite caja automática",
    "Fuel level": "Nivel de combustible", "Fuel tank level": "Nivel de combustible", "Fuel remaining": "Combustible restante",
    "Battery voltage": "Tensión batería", "Steering wheel angle": "Ángulo del volante", "Steering angle": "Ángulo del volante",
    "Barometric pressure": "Presión atmosférica", "Coolant temperature": "Temp. refrigerante",
    "Engine coolant temperature": "Temp. refrigerante", "Current gear": "Marcha engranada", "Gear": "Marcha",
    "Transmission gear": "Marcha", "Fuel rail pressure": "Presión del rail", "Engine torque": "Par motor",
    "Fuel temperature": "Temp. combustible", "Engine oil pressure": "Presión de aceite", "HV battery current": "Corriente batería HV",
    "Engine speed": "RPM motor", "Engine RPM": "RPM motor", "Front right tire pressure": "Presión neumático del. der.",
    "Front left tire pressure": "Presión neumático del. izq.", "Rear left tire pressure": "Presión neumático tras. izq.",
    "Rear right tire pressure": "Presión neumático tras. der.", "Front right tire temperature": "Temp. neumático del. der.",
    "Front left tire temperature": "Temp. neumático del. izq.", "Rear left tire temperature": "Temp. neumático tras. izq.",
    "Rear right tire temperature": "Temp. neumático tras. der.", "Ambient temperature": "Temp. exterior",
    "Ambient air temperature": "Temp. exterior", "Cylinder head temperature": "Temp. culata", "Intake air temperature": "Temp. aire admisión",
    "Boost pressure": "Presión del turbo", "Boost pressure, actual": "Presión del turbo (real)", "Turbo boost pressure": "Presión del turbo",
    "Diesel particulate filter differential pressure": "Presión diferencial FAP", "Auxiliary battery voltage": "Tensión batería auxiliar",
    "Engine run time": "Tiempo de motor en marcha", "Brake booster pressure": "Presión servofreno", "Brake pedal": "Pedal de freno",
    "Brake pedal position": "Pedal de freno", "Brake switch": "Interruptor de freno", "Brake pressure": "Presión de freno",
    "12V battery voltage": "Tensión batería 12 V", "12V battery current": "Corriente batería 12 V",
    "12V battery state of charge": "Carga batería 12 V", "12V battery temperature": "Temp. batería 12 V",
    "Battery current": "Corriente batería", "Battery temperature": "Temp. batería", "Battery state of charge": "Carga batería",
    "State of charge": "Carga batería", "HV battery charge": "Carga batería HV", "HV battery charge, displayed": "Carga batería HV (cuadro)",
    "HV battery voltage": "Tensión batería HV", "HV battery temperature": "Temp. batería HV",
    "HV battery temperature, minimum": "Temp. batería HV mínima", "HV battery temperature, maximum": "Temp. batería HV máxima",
    "HV battery health": "Salud batería HV", "HV battery coolant temperature": "Temp. refrigerante batería HV",
    "Exhaust gas recirculation temperature": "Temp. EGR", "Exhaust gas temperature 1": "Temp. gases de escape 1",
    "Exhaust gas temperature 2": "Temp. gases de escape 2", "Control module temperature": "Temp. centralita",
    "Control module voltage": "Tensión centralita", "Charge air temperature": "Temp. aire de sobrealimentación",
    "Parking brake": "Freno de mano", "Misfires, cylinder 1": "Fallos de encendido cil. 1",
    "Misfires, cylinder 2": "Fallos de encendido cil. 2", "Misfires, cylinder 3": "Fallos de encendido cil. 3",
    "Misfires, cylinder 4": "Fallos de encendido cil. 4", "Lateral acceleration": "Aceleración lateral",
    "Longitudinal acceleration": "Aceleración longitudinal", "Relative accelerator pedal position": "Pedal del acelerador (relativo)",
    "Fuel pressure": "Presión de combustible", "Air conditioning pressure": "Presión aire acondicionado",
    "Manifold pressure": "Presión del colector", "Intake manifold absolute pressure": "Presión del colector",
    "Cruise control speed": "Velocidad del control de crucero", "Cruise control": "Control de crucero",
    "Diesel particulate filter regeneration status": "Estado regeneración FAP", "Inverter temperature": "Temp. inversor",
    "In car temperature": "Temp. interior", "Cabin temperature": "Temp. interior", "Mass air flow": "Caudal de aire",
    "Ignition timing advance": "Avance de encendido", "Throttle position": "Posición mariposa", "Engine oil level": "Nivel de aceite",
    "Distance since last regeneration": "Km desde la última regeneración", "Motor temperature": "Temp. motor eléctrico",
    "Evaporator temperature": "Temp. evaporador", "Gear lever position": "Posición palanca de cambios",
    "Engine fuel rate": "Consumo de combustible", "Fuel flow": "Caudal de combustible", "Alternator load": "Carga del alternador",
}


def num(v):
    return ("%g" % v) if isinstance(v, float) else str(v)


def formula(fmt):
    bix, ln = fmt.get("bix", 0), fmt["len"]
    lsb = fmt.get("blsb", False) and ln > 8
    fn = ("S" if fmt.get("sign") else "") + ("RAWL" if lsb else "RAW")
    f = "%s(%d,%d)" % (fn, bix, ln)
    mul, div, add = fmt.get("mul", 1), fmt.get("div", 1), fmt.get("add", 0)
    if mul != 1:
        f += "*" + num(mul)
    if div != 1:
        f += "/" + num(div)
    if add:
        f += ("+" if add > 0 else "-") + num(abs(add))
    return f


def supported(c):
    hdr = c.get("hdr", "")
    if len(hdr) != 3 or any(k in c for k in ("eax", "tst", "pri")):
        return None
    if c.get("din") not in (None, "01"):
        return None
    if "rax" in c and c["rax"].upper() != "%03X" % (int(hdr, 16) + 8):
        return None
    (svc, pid), = c["cmd"].items()
    if svc not in ("22", "21"):
        return None
    return hdr.upper(), (svc + pid).upper()


def main(src, out):
    os.makedirs(out, exist_ok=True)
    index = {}
    for group, (makes, wmis) in GROUPS.items():
        cmds, seen, found = {}, set(), []
        for make in makes:
            f = os.path.join(src, make + "-main", "signalsets", "v3", "default.json")
            if not os.path.exists(f):
                continue
            found.append(make)
            for c in json.load(open(f, encoding="utf-8"))["commands"]:
                k = supported(c)
                if not k:
                    continue
                years = c.get("filter")
                entry = cmds.setdefault(k, {"h": k[0], "c": k[1], "s": []})
                if years:
                    entry["y"] = [years.get("from"), years.get("to"), years.get("years")]
                for s in c["signals"]:
                    fmt = s.get("fmt", {})
                    if "len" not in fmt or "map" in fmt:
                        continue        # enumeraciones: más adelante
                    # Las marcas de un grupo repiten los mismos datos con otro prefijo en el id
                    sig = (k, formula(fmt), s.get("name", "").lower())
                    if sig in seen:
                        continue
                    seen.add(sig)
                    name = s.get("name", s["id"])
                    entry["s"].append({"i": s["id"], "n": NAMES_ES.get(name, name), "p": s.get("path", ""),
                                       "f": formula(fmt), "u": UNITS.get(fmt.get("unit", ""), fmt.get("unit", ""))})
        commands = [v for v in cmds.values() if v["s"]]
        if not commands:
            continue
        data = {"group": group, "makes": found, "wmi": wmis,
                "source": "OBDb (github.com/OBDb), CC BY-SA 4.0", "commands": commands}
        text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
        open(os.path.join(out, group + ".json"), "w", encoding="utf-8").write(text)
        index[group] = {"makes": found, "wmi": wmis, "commands": len(commands),
                        "signals": sum(len(c["s"]) for c in commands)}
        print(group, found, len(commands), index[group]["signals"], "%d KB" % (len(text) // 1024))
    open(os.path.join(out, "index.json"), "w", encoding="utf-8").write(
        json.dumps(index, ensure_ascii=False, indent=1))


def download(dest):
    """Baja y descomprime el repo de cada marca de OBDb (github.com/OBDb/<Marca>)."""
    import io, urllib.request, zipfile
    os.makedirs(dest, exist_ok=True)
    for makes, _ in GROUPS.values():
        for make in makes:
            url = "https://codeload.github.com/OBDb/%s/zip/refs/heads/main" % make
            try:
                data = urllib.request.urlopen(url, timeout=60).read()
                zipfile.ZipFile(io.BytesIO(data)).extractall(dest)
                print("ok", make)
            except Exception as e:
                print("no", make, e)


if __name__ == "__main__":
    if sys.argv[1] == "--download":
        download(sys.argv[2])
    else:
        main(sys.argv[1], sys.argv[2])
